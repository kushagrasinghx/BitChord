package com.music.wavr.desktop.update

import com.music.wavr.desktop.WAVR_VERSION
import com.music.wavr.desktop.storage.DesktopOs
import com.music.wavr.desktop.storage.DesktopPaths
import java.io.Closeable
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.security.MessageDigest
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One installer asset attached to a GitHub release. */
data class UpdateAsset(
    val name: String,
    val url: String,
    val sizeBytes: Long,
)

/** The newest desktop release carrying an installer for this OS. */
data class DesktopUpdate(
    val tag: String,
    val version: String,
    val asset: UpdateAsset,
    val prerelease: Boolean,
    val htmlUrl: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState

    /** The running build is the newest desktop build published. */
    data class UpToDate(val latestVersion: String) : UpdateState
    data class Available(val update: DesktopUpdate) : UpdateState
    data class Downloading(val update: DesktopUpdate, val receivedBytes: Long, val totalBytes: Long) : UpdateState
    data class Verifying(val update: DesktopUpdate) : UpdateState
    data class ReadyToInstall(val update: DesktopUpdate, val filePath: String) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * In-app updater for wavr Desktop. Polls the flamex111/wavr GitHub releases,
 * picks the newest release that ships an installer for this OS (.msi/.exe,
 * .dmg, .deb), downloads it, verifies it against the `<asset>.sha256`
 * sidecar published next to it, then hands the file to the OS installer.
 *
 * Test hooks: WAVR_UPDATE_FEED_URL points the check at a staged releases
 * JSON, WAVR_UPDATE_VERSION_OVERRIDE pretends a different running version.
 */
class UpdateManager(
    private val currentVersion: String =
        System.getenv("WAVR_UPDATE_VERSION_OVERRIDE")?.takeIf { it.isNotBlank() } ?: WAVR_VERSION,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private val feedUrl: String =
        System.getenv("WAVR_UPDATE_FEED_URL")?.takeIf { it.isNotBlank() }
            ?: "https://api.github.com/repos/flamex111/wavr/releases?per_page=30"

    val runningVersion: String get() = currentVersion

    fun check(manual: Boolean = false) {
        if (_state.value is UpdateState.Checking) return
        _state.value = UpdateState.Checking
        scope.launch {
            try {
                val latest = fetchLatestDesktopRelease()
                _state.value = when {
                    latest == null -> if (manual) {
                        UpdateState.Failed(
                            "No ${osName()} installer found in the project's GitHub releases yet.",
                        )
                    } else {
                        UpdateState.Idle
                    }
                    compareVersions(latest.version, currentVersion) > 0 ->
                        UpdateState.Available(latest)
                    else -> UpdateState.UpToDate(latest.version)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The silent launch check never nags on network/server trouble;
                // only a manual "Check for updates" surfaces the failure.
                _state.value = if (manual) {
                    UpdateState.Failed("Update check failed: ${e.message ?: e.javaClass.simpleName}")
                } else {
                    UpdateState.Idle
                }
            }
        }
    }

    fun download(update: DesktopUpdate) {
        if (_state.value is UpdateState.Downloading || _state.value is UpdateState.Verifying) return
        scope.launch {
            try {
                val dir = File(DesktopPaths.cacheDir, "updates").apply { mkdirs() }
                val out = File(dir, update.asset.name)
                _state.value = UpdateState.Downloading(update, 0L, update.asset.sizeBytes)

                val request = HttpRequest.newBuilder(URI.create(update.asset.url))
                    .header("User-Agent", "wavr-desktop")
                    .GET()
                    .build()
                val response = client.send(request, BodyHandlers.ofInputStream())
                if (response.statusCode() !in 200..299) {
                    error("Download failed (HTTP ${response.statusCode()}).")
                }
                val total = update.asset.sizeBytes.takeIf { it > 0 }
                    ?: response.headers().firstValueAsLong("Content-Length").orElse(-1L)
                response.body().use { input ->
                    out.outputStream().use { fos ->
                        val buf = ByteArray(256 * 1024)
                        var received = 0L
                        var lastUi = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            fos.write(buf, 0, read)
                            received += read
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 200) {
                                _state.value = UpdateState.Downloading(update, received, total)
                                lastUi = now
                            }
                        }
                        _state.value = UpdateState.Downloading(update, received, total)
                    }
                }

                // Verify against the <asset>.sha256 sidecar before touching the OS installer.
                _state.value = UpdateState.Verifying(update)
                val sidecar = getString(update.asset.url + ".sha256")
                val expected = SHA256_HEX.find(sidecar)?.value?.lowercase()
                    ?: error("The release has no readable .sha256 sidecar for ${update.asset.name}.")
                val actual = sha256Of(out)
                if (actual != expected) {
                    out.delete()
                    error("Checksum mismatch; the downloaded file was discarded.")
                }
                _state.value = UpdateState.ReadyToInstall(update, out.absolutePath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = UpdateState.Failed(e.message ?: "Download failed.")
            }
        }
    }

    /**
     * Hand the verified installer to the OS.
     * Windows: msiexec / Start the exe, then the app exits so the installer can replace it.
     * macOS: opens the DMG (the user drags wavr into Applications), then the app exits.
     * Linux: opens the .deb in the system software installer; the app keeps running.
     */
    fun install(ready: UpdateState.ReadyToInstall, exitApp: () -> Unit) {
        val file = File(ready.filePath)
        try {
            when (DesktopPaths.os) {
                DesktopOs.WINDOWS -> {
                    if (file.extension.equals("msi", ignoreCase = true)) {
                        ProcessBuilder("msiexec", "/i", file.absolutePath).start()
                    } else {
                        ProcessBuilder(file.absolutePath).start()
                    }
                    exitApp()
                }
                DesktopOs.MACOS -> {
                    ProcessBuilder("open", file.absolutePath).start()
                    exitApp()
                }
                DesktopOs.LINUX -> {
                    ProcessBuilder("xdg-open", file.absolutePath).start()
                }
            }
        } catch (e: Exception) {
            _state.value = UpdateState.Failed("Could not launch the installer: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Back to Idle after a dismissed failure so a later manual check re-prompts. */
    fun reset() {
        _state.value = UpdateState.Idle
    }

    private fun fetchLatestDesktopRelease(): DesktopUpdate? {
        val request = HttpRequest.newBuilder(URI.create(feedUrl))
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "wavr-desktop")
            .GET()
            .build()
        val body = getString(request)
        val releases = json.decodeFromString<List<ReleaseDto>>(body)
        for (release in releases) {
            if (release.draft) continue
            val asset = pickOsAsset(release.assets) ?: continue
            val version = versionOf(asset.name, release.tagName) ?: continue
            return DesktopUpdate(
                tag = release.tagName,
                version = version,
                asset = UpdateAsset(asset.name, asset.downloadUrl, asset.size),
                prerelease = release.prerelease,
                htmlUrl = release.htmlUrl,
            )
        }
        return null
    }

    private fun pickOsAsset(assets: List<AssetDto>): AssetDto? {
        val extensions = when (DesktopPaths.os) {
            // Prefer the MSI: per-user install, cleaner upgrades.
            DesktopOs.WINDOWS -> listOf(".msi", ".exe")
            DesktopOs.MACOS -> listOf(".dmg")
            DesktopOs.LINUX -> listOf(".deb")
        }
        for (ext in extensions) {
            assets.firstOrNull { it.name.endsWith(ext, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    private fun versionOf(assetName: String, tag: String): String? {
        ASSET_VERSION.find(assetName)?.let { return it.groupValues[1] }
        return TAG_VERSION.find(tag)?.groupValues?.get(1)
    }

    private fun getString(url: String): String =
        getString(HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "wavr-desktop").GET().build())

    private fun getString(request: HttpRequest): String {
        val response = client.send(request, BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            error("Request failed (HTTP ${response.statusCode()}).")
        }
        return response.body()
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun osName(): String = when (DesktopPaths.os) {
        DesktopOs.WINDOWS -> "Windows"
        DesktopOs.MACOS -> "macOS"
        DesktopOs.LINUX -> "Linux"
    }

    override fun close() {
        scope.cancel()
    }

    @Serializable
    private data class ReleaseDto(
        @SerialName("tag_name") val tagName: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("html_url") val htmlUrl: String = "",
        val assets: List<AssetDto> = emptyList(),
    )

    @Serializable
    private data class AssetDto(
        val name: String,
        @SerialName("browser_download_url") val downloadUrl: String,
        val size: Long = 0L,
    )

    companion object {
        private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")
        private val ASSET_VERSION = Regex("""wavr-([0-9]+(?:\.[0-9A-Za-z]+)*)\.(?:msi|exe|dmg|deb)$""", RegexOption.IGNORE_CASE)
        private val TAG_VERSION = Regex("""([0-9]+(?:\.[0-9A-Za-z]+)*)$""")

        /** Dot-separated numeric compare: 1.10.2 > 1.10.1, 1.10.1 == 1.10.1. */
        fun compareVersions(a: String, b: String): Int {
            val pa = a.split('.')
            val pb = b.split('.')
            val n = maxOf(pa.size, pb.size)
            for (i in 0 until n) {
                val xa = pa.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
                val xb = pb.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
                if (xa != xb) return xa.compareTo(xb)
            }
            return 0
        }
    }
}
