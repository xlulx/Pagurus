// SPDX-License-Identifier: GPL-3.0-only
// The Vulkan renderer: shm buffers are copied into images and drawn as quads, blended, into the window's
// swapchain. Derived from DroidDeck's waylandcomp (https://github.com/Droid-Deck/DroidDeck, vk_present.c at
// dc71f4b6b).
#define VK_USE_PLATFORM_ANDROID_KHR
#include "vk_renderer.h"

#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vulkan/vulkan.h>
#include <wayland-server-protocol.h>

static const uint32_t quad_vert[] =
#include "quad.vert.inc"
    ;
static const uint32_t quad_frag[] =
#include "quad.frag.inc"
    ;

#define DESCRIPTORS_PER_POOL 64
/* Long enough for any frame; reached only when the GPU hangs. */
#define FENCE_TIMEOUT_NS 2000000000ull

struct descriptor_pool {
    VkDescriptorPool pool;
    int used;
    struct descriptor_pool *next;
};

struct comp_texture {
    int width, height;
    uint32_t format;
    VkImage image;
    VkDeviceMemory memory;
    VkImageView view;
    VkBuffer staging;
    VkDeviceMemory staging_memory;
    void *mapped;
    VkDescriptorSet set;
    struct descriptor_pool *pool;
    /* The staging buffer holds pixels the image does not have yet. */
    int dirty;
    /* The image has been written once: its layout is SHADER_READ_ONLY_OPTIMAL. */
    int ready;
    struct comp_texture *prev, *next;
};

struct swapchain {
    VkSwapchainKHR handle;
    VkFormat format;
    VkExtent2D extent;
    uint32_t count;
    VkImage *images;
    VkImageView *views;
    VkFramebuffer *framebuffers;
    VkSemaphore *rendered;
    VkRenderPass render_pass;
    VkPipeline pipeline;
};

static struct {
    void (*log)(const char *message);
    pthread_mutex_t lock;
    VkInstance instance;
    VkPhysicalDevice physical;
    VkPhysicalDeviceMemoryProperties memory;
    uint32_t family;
    VkDevice device;
    VkQueue queue;
    VkCommandPool command_pool;
    VkCommandBuffer cmd;
    VkFence fence;
    int submitted;
    VkSemaphore acquired;
    VkSampler sampler;
    VkDescriptorSetLayout set_layout;
    VkPipelineLayout pipeline_layout;
    VkShaderModule vert, frag;
    struct descriptor_pool *pools;
    struct comp_texture *textures;

    ANativeWindow *window;
    VkSurfaceKHR surface;
    struct swapchain swap;
    /* The window's size as Android gave it, 0 until then. */
    int width, height;
    int rebuild;
    int failed;
} g = {.lock = PTHREAD_MUTEX_INITIALIZER};

static struct comp_renderer g_renderer;

static void say(const char *fmt, ...) {
    if (!g.log) return;
    char line[256];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(line, sizeof(line), fmt, ap);
    va_end(ap);
    g.log(line);
}

static int memory_type(uint32_t bits, VkMemoryPropertyFlags want) {
    for (uint32_t i = 0; i < g.memory.memoryTypeCount; i++)
        if ((bits & (1u << i)) && (g.memory.memoryTypes[i].propertyFlags & want) == want) return (int)i;
    return -1;
}

static int allocate(VkMemoryRequirements req, VkMemoryPropertyFlags want, VkDeviceMemory *memory) {
    int type = memory_type(req.memoryTypeBits, want);
    if (type < 0) return -1;
    VkMemoryAllocateInfo info = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = req.size, .memoryTypeIndex = (uint32_t)type};
    return vkAllocateMemory(g.device, &info, NULL, memory) == VK_SUCCESS ? 0 : -1;
}

/* The last frame's commands are done: what they used can change. */
static void wait_frame(void) {
    if (!g.submitted) return;
    if (vkWaitForFences(g.device, 1, &g.fence, VK_TRUE, FENCE_TIMEOUT_NS) != VK_SUCCESS) {
        say("the GPU did not finish a frame");
        g.failed = 1;
        vkDeviceWaitIdle(g.device);
    }
    g.submitted = 0;
}

/* ---- device */

static VkShaderModule shader(const uint32_t *code, size_t size) {
    VkShaderModuleCreateInfo info = {.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, .codeSize = size, .pCode = code};
    VkShaderModule module = VK_NULL_HANDLE;
    vkCreateShaderModule(g.device, &info, NULL, &module);
    return module;
}

static int device_init(void) {
    const char *instance_extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
    VkApplicationInfo app = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "Pagurus", .apiVersion = VK_API_VERSION_1_0};
    VkInstanceCreateInfo instance_info = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app,
        .enabledExtensionCount = 2, .ppEnabledExtensionNames = instance_extensions};
    if (vkCreateInstance(&instance_info, NULL, &g.instance) != VK_SUCCESS) {
        say("no Vulkan instance");
        return -1;
    }
    uint32_t count = 1;
    VkResult r = vkEnumeratePhysicalDevices(g.instance, &count, &g.physical);
    if ((r != VK_SUCCESS && r != VK_INCOMPLETE) || count == 0) {
        say("no Vulkan device");
        return -1;
    }
    VkPhysicalDeviceProperties properties;
    vkGetPhysicalDeviceProperties(g.physical, &properties);
    vkGetPhysicalDeviceMemoryProperties(g.physical, &g.memory);

    VkQueueFamilyProperties families[16];
    count = 16;
    vkGetPhysicalDeviceQueueFamilyProperties(g.physical, &count, families);
    g.family = UINT32_MAX;
    for (uint32_t i = 0; i < count && g.family == UINT32_MAX; i++)
        if (families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) g.family = i;
    if (g.family == UINT32_MAX) {
        say("no graphics queue");
        return -1;
    }

    float priority = 1.0f;
    VkDeviceQueueCreateInfo queue_info = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = g.family, .queueCount = 1,
        .pQueuePriorities = &priority};
    const char *device_extensions[] = {VK_KHR_SWAPCHAIN_EXTENSION_NAME};
    VkDeviceCreateInfo device_info = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1, .pQueueCreateInfos = &queue_info,
        .enabledExtensionCount = 1, .ppEnabledExtensionNames = device_extensions};
    if (vkCreateDevice(g.physical, &device_info, NULL, &g.device) != VK_SUCCESS) {
        say("no Vulkan device for %s", properties.deviceName);
        return -1;
    }
    vkGetDeviceQueue(g.device, g.family, 0, &g.queue);

    VkCommandPoolCreateInfo pool_info = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
        .queueFamilyIndex = g.family};
    VkCommandBufferAllocateInfo cmd_info = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
        .commandBufferCount = 1};
    VkFenceCreateInfo fence_info = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    VkSemaphoreCreateInfo semaphore_info = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    VkSamplerCreateInfo sampler_info = {
        .sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO, .magFilter = VK_FILTER_LINEAR, .minFilter = VK_FILTER_LINEAR,
        .mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST, .addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, .addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE};
    VkDescriptorSetLayoutBinding binding = {
        .binding = 0, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .descriptorCount = 1,
        .stageFlags = VK_SHADER_STAGE_FRAGMENT_BIT};
    VkDescriptorSetLayoutCreateInfo set_info = {
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO, .bindingCount = 1, .pBindings = &binding};
    if (vkCreateCommandPool(g.device, &pool_info, NULL, &g.command_pool) != VK_SUCCESS) return -1;
    cmd_info.commandPool = g.command_pool;
    if (vkAllocateCommandBuffers(g.device, &cmd_info, &g.cmd) != VK_SUCCESS) return -1;
    if (vkCreateFence(g.device, &fence_info, NULL, &g.fence) != VK_SUCCESS) return -1;
    if (vkCreateSemaphore(g.device, &semaphore_info, NULL, &g.acquired) != VK_SUCCESS) return -1;
    if (vkCreateSampler(g.device, &sampler_info, NULL, &g.sampler) != VK_SUCCESS) return -1;
    if (vkCreateDescriptorSetLayout(g.device, &set_info, NULL, &g.set_layout) != VK_SUCCESS) return -1;
    VkPushConstantRange push = {.stageFlags = VK_SHADER_STAGE_VERTEX_BIT, .size = 8 * sizeof(float)};
    VkPipelineLayoutCreateInfo layout_info = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO, .setLayoutCount = 1, .pSetLayouts = &g.set_layout,
        .pushConstantRangeCount = 1, .pPushConstantRanges = &push};
    if (vkCreatePipelineLayout(g.device, &layout_info, NULL, &g.pipeline_layout) != VK_SUCCESS) return -1;
    g.vert = shader(quad_vert, sizeof(quad_vert));
    g.frag = shader(quad_frag, sizeof(quad_frag));
    if (!g.vert || !g.frag) return -1;
    say("Vulkan: %s, driver %u.%u.%u", properties.deviceName, VK_VERSION_MAJOR(properties.driverVersion),
        VK_VERSION_MINOR(properties.driverVersion), VK_VERSION_PATCH(properties.driverVersion));
    return 0;
}

/* ---- textures */

static VkDescriptorSet allocate_set(struct descriptor_pool **owner) {
    struct descriptor_pool *p;
    for (p = g.pools; p; p = p->next)
        if (p->used < DESCRIPTORS_PER_POOL) break;
    if (!p) {
        p = calloc(1, sizeof(*p));
        if (!p) return VK_NULL_HANDLE;
        VkDescriptorPoolSize size = {.type = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .descriptorCount = DESCRIPTORS_PER_POOL};
        VkDescriptorPoolCreateInfo info = {
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO, .flags = VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT,
            .maxSets = DESCRIPTORS_PER_POOL, .poolSizeCount = 1, .pPoolSizes = &size};
        if (vkCreateDescriptorPool(g.device, &info, NULL, &p->pool) != VK_SUCCESS) {
            free(p);
            return VK_NULL_HANDLE;
        }
        p->next = g.pools;
        g.pools = p;
    }
    VkDescriptorSetAllocateInfo info = {
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO, .descriptorPool = p->pool, .descriptorSetCount = 1,
        .pSetLayouts = &g.set_layout};
    VkDescriptorSet set = VK_NULL_HANDLE;
    if (vkAllocateDescriptorSets(g.device, &info, &set) != VK_SUCCESS) return VK_NULL_HANDLE;
    p->used++;
    *owner = p;
    return set;
}

static void texture_free(struct comp_texture *t) {
    if (t->prev) t->prev->next = t->next;
    else if (g.textures == t) g.textures = t->next;
    if (t->next) t->next->prev = t->prev;
    if (t->set) {
        vkFreeDescriptorSets(g.device, t->pool->pool, 1, &t->set);
        t->pool->used--;
    }
    if (t->view) vkDestroyImageView(g.device, t->view, NULL);
    if (t->image) vkDestroyImage(g.device, t->image, NULL);
    if (t->memory) vkFreeMemory(g.device, t->memory, NULL);
    if (t->staging) vkDestroyBuffer(g.device, t->staging, NULL);
    if (t->staging_memory) vkFreeMemory(g.device, t->staging_memory, NULL);
    free(t);
}

static struct comp_texture *texture_new(int width, int height, uint32_t format) {
    struct comp_texture *t = calloc(1, sizeof(*t));
    if (!t) return NULL;
    t->width = width;
    t->height = height;
    t->format = format;
    t->next = g.textures;
    if (g.textures) g.textures->prev = t;
    g.textures = t;

    VkImageCreateInfo image_info = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .imageType = VK_IMAGE_TYPE_2D, .format = VK_FORMAT_B8G8R8A8_UNORM,
        .extent = {(uint32_t)width, (uint32_t)height, 1}, .mipLevels = 1, .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT, .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED};
    VkMemoryRequirements req;
    if (vkCreateImage(g.device, &image_info, NULL, &t->image) != VK_SUCCESS) goto fail;
    vkGetImageMemoryRequirements(g.device, t->image, &req);
    if (allocate(req, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, &t->memory) != 0) goto fail;
    if (vkBindImageMemory(g.device, t->image, t->memory, 0) != VK_SUCCESS) goto fail;

    /* XRGB: the fourth byte is not alpha. */
    VkComponentSwizzle alpha = format == WL_SHM_FORMAT_XRGB8888 ? VK_COMPONENT_SWIZZLE_ONE : VK_COMPONENT_SWIZZLE_IDENTITY;
    VkImageViewCreateInfo view_info = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = t->image, .viewType = VK_IMAGE_VIEW_TYPE_2D,
        .format = VK_FORMAT_B8G8R8A8_UNORM, .components = {.a = alpha},
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}};
    if (vkCreateImageView(g.device, &view_info, NULL, &t->view) != VK_SUCCESS) goto fail;

    VkBufferCreateInfo buffer_info = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = (VkDeviceSize)width * height * 4,
        .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT};
    if (vkCreateBuffer(g.device, &buffer_info, NULL, &t->staging) != VK_SUCCESS) goto fail;
    vkGetBufferMemoryRequirements(g.device, t->staging, &req);
    if (allocate(req, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, &t->staging_memory) != 0)
        goto fail;
    if (vkBindBufferMemory(g.device, t->staging, t->staging_memory, 0) != VK_SUCCESS) goto fail;
    if (vkMapMemory(g.device, t->staging_memory, 0, VK_WHOLE_SIZE, 0, &t->mapped) != VK_SUCCESS) goto fail;

    t->set = allocate_set(&t->pool);
    if (!t->set) goto fail;
    VkDescriptorImageInfo image = {.sampler = g.sampler, .imageView = t->view, .imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkWriteDescriptorSet write = {
        .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = t->set, .descriptorCount = 1,
        .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &image};
    vkUpdateDescriptorSets(g.device, 1, &write, 0, NULL);
    return t;

fail:
    say("cannot make a %dx%d texture", width, height);
    texture_free(t);
    return NULL;
}

static int upload(void *data, struct comp_texture **texture, const void *pixels, int width, int height, int stride,
                  uint32_t format) {
    if (width <= 0 || height <= 0 || stride < width * 4) return -1;
    pthread_mutex_lock(&g.lock);
    wait_frame();
    struct comp_texture *t = *texture;
    if (t && (t->width != width || t->height != height || t->format != format)) {
        texture_free(t);
        t = *texture = NULL;
    }
    if (!t) t = *texture = texture_new(width, height, format);
    if (t) {
        for (int y = 0; y < height; y++)
            memcpy((char *)t->mapped + (size_t)y * width * 4, (const char *)pixels + (size_t)y * stride, (size_t)width * 4);
        t->dirty = 1;
    }
    pthread_mutex_unlock(&g.lock);
    return t ? 0 : -1;
}

static void destroy(void *data, struct comp_texture *texture) {
    if (!texture) return;
    pthread_mutex_lock(&g.lock);
    wait_frame();
    texture_free(texture);
    pthread_mutex_unlock(&g.lock);
}

static void record_copies(VkCommandBuffer cmd) {
    for (struct comp_texture *t = g.textures; t; t = t->next) {
        if (!t->dirty) continue;
        VkImageMemoryBarrier to_copy = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = t->ready ? VK_ACCESS_SHADER_READ_BIT : 0,
            .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .oldLayout = t->ready ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED,
            .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = t->image,
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}};
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0,
                             NULL, 1, &to_copy);
        VkBufferImageCopy region = {
            .imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}, .imageExtent = {(uint32_t)t->width, (uint32_t)t->height, 1}};
        vkCmdCopyBufferToImage(cmd, t->staging, t->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
        VkImageMemoryBarrier to_read = to_copy;
        to_read.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        to_read.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        to_read.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        to_read.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, 0, NULL, 0,
                             NULL, 1, &to_read);
        t->dirty = 0;
        t->ready = 1;
    }
}

/* ---- the window's swapchain */

static void swapchain_destroy(void) {
    struct swapchain *s = &g.swap;
    for (uint32_t i = 0; i < s->count; i++) {
        if (s->framebuffers && s->framebuffers[i]) vkDestroyFramebuffer(g.device, s->framebuffers[i], NULL);
        if (s->views && s->views[i]) vkDestroyImageView(g.device, s->views[i], NULL);
        if (s->rendered && s->rendered[i]) vkDestroySemaphore(g.device, s->rendered[i], NULL);
    }
    free(s->images);
    free(s->views);
    free(s->framebuffers);
    free(s->rendered);
    if (s->pipeline) vkDestroyPipeline(g.device, s->pipeline, NULL);
    if (s->render_pass) vkDestroyRenderPass(g.device, s->render_pass, NULL);
    if (s->handle) vkDestroySwapchainKHR(g.device, s->handle, NULL);
    memset(s, 0, sizeof(*s));
}

static int pipeline_create(struct swapchain *s) {
    VkAttachmentDescription attachment = {
        .format = s->format, .samples = VK_SAMPLE_COUNT_1_BIT, .loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR,
        .storeOp = VK_ATTACHMENT_STORE_OP_STORE, .stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE,
        .stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE, .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
        .finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR};
    VkAttachmentReference color = {.attachment = 0, .layout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription subpass = {
        .pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS, .colorAttachmentCount = 1, .pColorAttachments = &color};
    /* The image is written only after the acquire semaphore, which the submit waits on at this stage. */
    VkSubpassDependency dependency = {
        .srcSubpass = VK_SUBPASS_EXTERNAL, .srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
        .dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, .dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT};
    VkRenderPassCreateInfo pass_info = {
        .sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO, .attachmentCount = 1, .pAttachments = &attachment,
        .subpassCount = 1, .pSubpasses = &subpass, .dependencyCount = 1, .pDependencies = &dependency};
    if (vkCreateRenderPass(g.device, &pass_info, NULL, &s->render_pass) != VK_SUCCESS) return -1;

    VkPipelineShaderStageCreateInfo stages[2] = {
        {.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_VERTEX_BIT,
         .module = g.vert, .pName = "main"},
        {.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_FRAGMENT_BIT,
         .module = g.frag, .pName = "main"},
    };
    VkPipelineVertexInputStateCreateInfo input = {.sType = VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
    VkPipelineInputAssemblyStateCreateInfo assembly = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO, .topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP};
    VkPipelineViewportStateCreateInfo viewport = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO, .viewportCount = 1, .scissorCount = 1};
    VkPipelineRasterizationStateCreateInfo raster = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO, .polygonMode = VK_POLYGON_MODE_FILL,
        .cullMode = VK_CULL_MODE_NONE, .lineWidth = 1.0f};
    VkPipelineMultisampleStateCreateInfo multisample = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO, .rasterizationSamples = VK_SAMPLE_COUNT_1_BIT};
    /* Wayland buffers have premultiplied alpha. */
    VkPipelineColorBlendAttachmentState blend = {
        .blendEnable = VK_TRUE, .srcColorBlendFactor = VK_BLEND_FACTOR_ONE,
        .dstColorBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, .colorBlendOp = VK_BLEND_OP_ADD,
        .srcAlphaBlendFactor = VK_BLEND_FACTOR_ONE, .dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
        .alphaBlendOp = VK_BLEND_OP_ADD, .colorWriteMask = 0xf};
    VkPipelineColorBlendStateCreateInfo blending = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO, .attachmentCount = 1, .pAttachments = &blend};
    VkDynamicState dynamic_states[] = {VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR};
    VkPipelineDynamicStateCreateInfo dynamic = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO, .dynamicStateCount = 2, .pDynamicStates = dynamic_states};
    VkGraphicsPipelineCreateInfo info = {
        .sType = VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO, .stageCount = 2, .pStages = stages,
        .pVertexInputState = &input, .pInputAssemblyState = &assembly, .pViewportState = &viewport,
        .pRasterizationState = &raster, .pMultisampleState = &multisample, .pColorBlendState = &blending,
        .pDynamicState = &dynamic, .layout = g.pipeline_layout, .renderPass = s->render_pass};
    return vkCreateGraphicsPipelines(g.device, VK_NULL_HANDLE, 1, &info, NULL, &s->pipeline) == VK_SUCCESS ? 0 : -1;
}

static int swapchain_create(void) {
    struct swapchain *s = &g.swap;
    if (!g.surface) {
        VkAndroidSurfaceCreateInfoKHR info = {.sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR, .window = g.window};
        if (vkCreateAndroidSurfaceKHR(g.instance, &info, NULL, &g.surface) != VK_SUCCESS) {
            say("cannot use the window");
            return -1;
        }
        VkBool32 supported = VK_FALSE;
        vkGetPhysicalDeviceSurfaceSupportKHR(g.physical, g.family, g.surface, &supported);
        if (!supported) {
            say("the graphics queue cannot show in the window");
            return -1;
        }
    }
    VkSurfaceCapabilitiesKHR caps;
    if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(g.physical, g.surface, &caps) != VK_SUCCESS) return -1;
    VkSurfaceFormatKHR formats[32];
    uint32_t count = 32;
    VkResult r = vkGetPhysicalDeviceSurfaceFormatsKHR(g.physical, g.surface, &count, formats);
    if ((r != VK_SUCCESS && r != VK_INCOMPLETE) || count == 0) return -1;
    VkSurfaceFormatKHR chosen = formats[0];
    for (uint32_t i = 0; i < count; i++)
        if (formats[i].format == VK_FORMAT_R8G8B8A8_UNORM || formats[i].format == VK_FORMAT_B8G8R8A8_UNORM) {
            chosen = formats[i];
            break;
        }

    /* Not currentExtent: Android gives it in the display's natural orientation, so on a rotated display it is the
     * window's size turned, and identity frames of that size are stretched into the window. */
    VkExtent2D extent = {(uint32_t)g.width, (uint32_t)g.height};
    if (!g.width || !g.height) {
        extent.width = (uint32_t)ANativeWindow_getWidth(g.window);
        extent.height = (uint32_t)ANativeWindow_getHeight(g.window);
    }
    if (extent.width == 0 || extent.height == 0) return -1;
    uint32_t images = caps.minImageCount + 1;
    if (caps.maxImageCount && images > caps.maxImageCount) images = caps.maxImageCount;
    VkCompositeAlphaFlagBitsKHR alpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    if (!(caps.supportedCompositeAlpha & alpha)) alpha = VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
    /* Identity even when the display is rotated: Android rotates the frames, and frames stay upright. */
    VkSurfaceTransformFlagBitsKHR transform = (caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR)
                                                  ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR
                                                  : caps.currentTransform;
    VkSwapchainCreateInfoKHR info = {
        .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR, .surface = g.surface, .minImageCount = images,
        .imageFormat = chosen.format, .imageColorSpace = chosen.colorSpace, .imageExtent = extent,
        .imageArrayLayers = 1, .imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
        .imageSharingMode = VK_SHARING_MODE_EXCLUSIVE, .preTransform = transform, .compositeAlpha = alpha,
        .presentMode = VK_PRESENT_MODE_FIFO_KHR, .clipped = VK_TRUE};
    if (vkCreateSwapchainKHR(g.device, &info, NULL, &s->handle) != VK_SUCCESS) {
        say("cannot make a %ux%u swapchain", extent.width, extent.height);
        return -1;
    }
    s->format = chosen.format;
    s->extent = extent;
    if (pipeline_create(s) != 0) return -1;
    if (vkGetSwapchainImagesKHR(g.device, s->handle, &s->count, NULL) != VK_SUCCESS || s->count == 0) return -1;
    s->images = calloc(s->count, sizeof(*s->images));
    s->views = calloc(s->count, sizeof(*s->views));
    s->framebuffers = calloc(s->count, sizeof(*s->framebuffers));
    s->rendered = calloc(s->count, sizeof(*s->rendered));
    if (!s->images || !s->views || !s->framebuffers || !s->rendered) return -1;
    if (vkGetSwapchainImagesKHR(g.device, s->handle, &s->count, s->images) != VK_SUCCESS) return -1;
    for (uint32_t i = 0; i < s->count; i++) {
        VkImageViewCreateInfo view_info = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = s->images[i], .viewType = VK_IMAGE_VIEW_TYPE_2D,
            .format = s->format, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}};
        if (vkCreateImageView(g.device, &view_info, NULL, &s->views[i]) != VK_SUCCESS) return -1;
        VkFramebufferCreateInfo framebuffer_info = {
            .sType = VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO, .renderPass = s->render_pass, .attachmentCount = 1,
            .pAttachments = &s->views[i], .width = extent.width, .height = extent.height, .layers = 1};
        if (vkCreateFramebuffer(g.device, &framebuffer_info, NULL, &s->framebuffers[i]) != VK_SUCCESS) return -1;
        VkSemaphoreCreateInfo semaphore_info = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        if (vkCreateSemaphore(g.device, &semaphore_info, NULL, &s->rendered[i]) != VK_SUCCESS) return -1;
    }
    say("window %ux%u, %u images", extent.width, extent.height, s->count);
    return 0;
}

static void window_release(void) {
    wait_frame();
    vkQueueWaitIdle(g.queue);
    swapchain_destroy();
    if (g.surface) vkDestroySurfaceKHR(g.instance, g.surface, NULL);
    g.surface = VK_NULL_HANDLE;
    if (g.window) ANativeWindow_release(g.window);
    g.window = NULL;
}

void vk_renderer_set_window(ANativeWindow *window) {
    pthread_mutex_lock(&g.lock);
    if (window != g.window) {
        window_release();
        if (window) ANativeWindow_acquire(window);
        g.window = window;
        g.failed = 0;
    }
    /* Also when the same window changed size. */
    g.rebuild = 1;
    pthread_mutex_unlock(&g.lock);
}

void vk_renderer_set_size(int width, int height) {
    pthread_mutex_lock(&g.lock);
    if (width != g.width || height != g.height) g.rebuild = 1;
    g.width = width;
    g.height = height;
    pthread_mutex_unlock(&g.lock);
}

/* ---- drawing */

static void record_frame(uint32_t image, const struct comp_draw_item *items, int count) {
    struct swapchain *s = &g.swap;
    VkCommandBufferBeginInfo begin = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    vkResetCommandBuffer(g.cmd, 0);
    vkBeginCommandBuffer(g.cmd, &begin);
    record_copies(g.cmd);
    VkClearValue black = {.color = {{0.0f, 0.0f, 0.0f, 1.0f}}};
    VkRenderPassBeginInfo pass = {
        .sType = VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO, .renderPass = s->render_pass,
        .framebuffer = s->framebuffers[image], .renderArea = {{0, 0}, s->extent}, .clearValueCount = 1,
        .pClearValues = &black};
    vkCmdBeginRenderPass(g.cmd, &pass, VK_SUBPASS_CONTENTS_INLINE);
    vkCmdBindPipeline(g.cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, s->pipeline);
    VkViewport viewport = {0, 0, (float)s->extent.width, (float)s->extent.height, 0, 1};
    VkRect2D scissor = {{0, 0}, s->extent};
    vkCmdSetViewport(g.cmd, 0, 1, &viewport);
    vkCmdSetScissor(g.cmd, 0, 1, &scissor);
    float w = (float)s->extent.width, h = (float)s->extent.height;
    for (int i = 0; i < count; i++) {
        const struct comp_draw_item *it = &items[i];
        struct comp_texture *t = it->texture;
        if (!t || !t->ready) continue;
        float rects[8] = {
            it->x / w * 2 - 1, it->y / h * 2 - 1, (it->x + it->width) / w * 2 - 1, (it->y + it->height) / h * 2 - 1,
            it->src_x / t->width, it->src_y / t->height, (it->src_x + it->src_width) / t->width,
            (it->src_y + it->src_height) / t->height,
        };
        vkCmdBindDescriptorSets(g.cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, g.pipeline_layout, 0, 1, &t->set, 0, NULL);
        vkCmdPushConstants(g.cmd, g.pipeline_layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(rects), rects);
        vkCmdDraw(g.cmd, 4, 1, 0, 0);
    }
    vkCmdEndRenderPass(g.cmd);
    vkEndCommandBuffer(g.cmd);
}

static int draw(void *data, const struct comp_draw_item *items, int count) {
    pthread_mutex_lock(&g.lock);
    int shown = 0;
    if (!g.window || g.failed) goto out;
    wait_frame();
    uint32_t image;
    VkResult r = VK_ERROR_OUT_OF_DATE_KHR;
    /* Once more after rebuilding for a window that changed size. */
    for (int attempt = 0; attempt < 2 && r == VK_ERROR_OUT_OF_DATE_KHR; attempt++) {
        if (g.rebuild && g.swap.handle) {
            vkQueueWaitIdle(g.queue);
            swapchain_destroy();
        }
        g.rebuild = 0;
        if (!g.swap.handle && swapchain_create() != 0) {
            swapchain_destroy();
            g.failed = 1;
            goto out;
        }
        r = vkAcquireNextImageKHR(g.device, g.swap.handle, FENCE_TIMEOUT_NS, g.acquired, VK_NULL_HANDLE, &image);
        if (r == VK_ERROR_OUT_OF_DATE_KHR) g.rebuild = 1;
    }
    if (r != VK_SUCCESS && r != VK_SUBOPTIMAL_KHR) {
        say("cannot get a window image (%d)", r);
        goto out;
    }
    record_frame(image, items, count);
    VkPipelineStageFlags stage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    VkSubmitInfo submit = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .waitSemaphoreCount = 1, .pWaitSemaphores = &g.acquired,
        .pWaitDstStageMask = &stage, .commandBufferCount = 1, .pCommandBuffers = &g.cmd, .signalSemaphoreCount = 1,
        .pSignalSemaphores = &g.swap.rendered[image]};
    vkResetFences(g.device, 1, &g.fence);
    if (vkQueueSubmit(g.queue, 1, &submit, g.fence) != VK_SUCCESS) {
        say("the GPU refused a frame");
        g.failed = 1;
        goto out;
    }
    g.submitted = 1;
    VkPresentInfoKHR present = {
        .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, .waitSemaphoreCount = 1, .pWaitSemaphores = &g.swap.rendered[image],
        .swapchainCount = 1, .pSwapchains = &g.swap.handle, .pImageIndices = &image};
    r = vkQueuePresentKHR(g.queue, &present);
    /* SUBOPTIMAL comes with a rotated display, which the identity transform accepts. */
    if (r == VK_ERROR_OUT_OF_DATE_KHR) g.rebuild = 1;
    shown = 1;
out:
    pthread_mutex_unlock(&g.lock);
    return shown;
}

const struct comp_renderer *vk_renderer_create(void (*log)(const char *message)) {
    g.log = log;
    if (device_init() != 0) {
        say("Vulkan did not start");
        return NULL;
    }
    g_renderer = (struct comp_renderer){.upload = upload, .destroy = destroy, .draw = draw};
    return &g_renderer;
}
