package io.github.xlulx.pagurus.runtime

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A downloadable component (the rootfs now; later the desktop pack, drivers), as listed in catalog.json of the
 * public xlulx/Pagurus-Components repository.
 */
data class Component(
    val name: String,
    val version: String,
    val url: String,
    val sha256: String,
    val size: Long,
    /** The oldest app (versionCode) that can use this version. */
    val minAppVersionCode: Long = 1,
) {
    val fileName: String get() = url.substringAfterLast('/')
}

/**
 * Reads the components catalog (written by tools/components/update-catalog), so new rootfs versions need no app
 * release.
 */
object ComponentCatalog {
    const val URL = "https://raw.githubusercontent.com/xlulx/Pagurus-Components/main/catalog.json"
    const val SCHEMA = 1

    /**
     * The rootfs this app version was built with, for when the catalog cannot be read (offline): installing from
     * a file is then checked against it.
     */
    val BUILT_IN_ROOTFS = Component(
        name = "rootfs",
        version = "4",
        url = "https://github.com/xlulx/Pagurus-Components/releases/download/rootfs-4/pagurus-rootfs-4.tar.xz",
        sha256 = "23c5d7ff917a234615eb0139fac606fd3135f53fe7f2d111bb60f90f332c7381",
        size = 156_271_032,
    )

    /** Components that [appVersionCode] can use, by name. Malformed entries are skipped. */
    fun parse(json: String, appVersionCode: Long): Map<String, Component> {
        val root = JSONObject(json)
        val schema = root.optInt("schema", -1)
        if (schema != SCHEMA) throw IOException("unsupported catalog schema $schema")
        val components = root.optJSONObject("components") ?: return emptyMap()
        val result = LinkedHashMap<String, Component>()
        for (name in components.keys()) {
            val entry = components.optJSONObject(name) ?: continue
            val component = Component(
                name = name,
                version = entry.optString("version"),
                url = entry.optString("url"),
                sha256 = entry.optString("sha256").lowercase(),
                size = entry.optLong("size", -1),
                minAppVersionCode = entry.optLong("minAppVersionCode", 1),
            )
            if (!component.isValid() || component.minAppVersionCode > appVersionCode) continue
            result[name] = component
        }
        return result
    }

    /** Downloads and parses the catalog. Blocking: call it off the main thread. */
    fun fetch(appVersionCode: Long, url: String = URL): Map<String, Component> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Cache-Control", "no-cache")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("catalog: HTTP ${connection.responseCode}")
            }
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            return parse(text, appVersionCode)
        } finally {
            connection.disconnect()
        }
    }

    private fun Component.isValid() =
        version.isNotEmpty() && url.startsWith("https://") && size > 0 &&
            sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }
}
