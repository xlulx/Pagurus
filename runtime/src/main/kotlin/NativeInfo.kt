package io.github.xlulx.pagurus.runtime

/** Proves that the NDK build and the packaged native library work on a device. */
object NativeInfo {
    private val loaded: Result<Unit> = runCatching { System.loadLibrary("pagurus") }

    private external fun nativeDescribe(): String

    fun describe(): String = loaded.fold(
        onSuccess = { nativeDescribe() },
        onFailure = { "native library not loaded: ${it.message}" },
    )
}
