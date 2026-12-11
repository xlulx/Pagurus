package io.github.xlulx.pagurus.runtime

/** [id] is what the guest sees in PAGURUS_BACKEND. */
enum class RuntimeBackend(val id: String) {
    PROOT_FASTPATH("proot-fastpath"),

    PROOT("proot"),
}
