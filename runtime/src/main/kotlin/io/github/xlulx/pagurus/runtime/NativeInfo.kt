package io.github.xlulx.pagurus.runtime

/**
 * Proves that the NDK build and the packaged native library work on a device.
 * It goes away, or becomes a real diagnostics call, once the runtime has
 * native code of its own.
 */
object NativeInfo {
    private val loaded: Result<Unit> = runCatching { System.loadLibrary("pagurus") }

    private external fun nativeDescribe(): String

    /** A one-line description of the native library, or why it did not load. */
    fun describe(): String = loaded.fold(
        onSuccess = { nativeDescribe() },
        onFailure = { "native library not loaded: ${it.message}" },
    )
}
