package com.music.wavr.desktop.storage

import com.music.bitchord.data.innertube.InnerTubeXResolver
import java.io.File
import java.util.Properties

/**
 * Properties-backed [InnerTubeXResolver.ConfigStore] for JVM Desktop.
 */
class DesktopConfigStore(
    private val file: File = File(DesktopPaths.dataDir, "innertubex.properties"),
) : InnerTubeXResolver.ConfigStore {
    private val props = Properties()
    private val lock = Any()

    init {
        if (file.isFile) {
            runCatching { file.inputStream().use(props::load) }
        }
    }

    override fun getString(key: String): String? = synchronized(lock) {
        props.getProperty(key)
    }

    override fun getLong(key: String): Long? = synchronized(lock) {
        props.getProperty(key)?.toLongOrNull()
    }

    override fun putString(key: String, value: String) = synchronized(lock) {
        props.setProperty(key, value)
        flush()
    }

    override fun putLong(key: String, value: Long) = synchronized(lock) {
        props.setProperty(key, value.toString())
        flush()
    }

    private fun flush() {
        runCatching {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, "wavr desktop InnerTubeX cache") }
        }
    }
}
