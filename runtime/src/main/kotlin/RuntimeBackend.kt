package io.github.xlulx.pagurus.runtime

/** How processes in the Linux environment run; [id] is what the guest sees in PAGURUS_BACKEND. */
enum class RuntimeBackend(val id: String) {
    /** proot, with the fast path library answering most file calls in the guest itself. */
    PROOT_FASTPATH("proot-fastpath"),

    /** proot alone: it stops each traced call. */
    PROOT("proot"),
}
