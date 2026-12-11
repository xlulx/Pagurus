// SPDX-License-Identifier: GPL-3.0-only
// Derived from DroidDeck's waylandcomp (https://github.com/Droid-Deck/DroidDeck, blend.frag at dc71f4b6b).
#version 450
layout(binding = 0) uniform sampler2D surface;
layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

void main() {
    color = texture(surface, uv);
}
