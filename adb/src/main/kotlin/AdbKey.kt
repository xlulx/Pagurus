package io.github.xlulx.pagurus.adb

import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore
import okio.Path.Companion.toOkioPath
import java.io.File

/** The app's adb key. It stays in app-private storage, outside the Linux environment. */
object AdbKey {
    fun file(filesDir: File) = File(filesDir, "adb/adbkey.pem")

    fun exists(filesDir: File) = file(filesDir).isFile

    /** Kadb creates the key on first use. */
    fun use(filesDir: File) {
        val key = file(filesDir)
        key.parentFile?.mkdirs()
        KadbCert.configure(OkioFilePrivateKeyStore(key.toOkioPath()))
    }

    fun forget(filesDir: File) {
        use(filesDir)
        KadbCert.clear()
        file(filesDir).delete()
    }
}
