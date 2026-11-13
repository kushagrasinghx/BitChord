package com.music.bitchord.desktop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine

/** One place the samples can be sent. */
internal data class DesktopAudioDevice(val id: String, val name: String, val description: String)

/** Status of an audio output stream for multi-device monitoring. */
internal enum class DeviceOutputStatus {
    ACTIVE,
    CONNECTING,
    DISCONNECTED,
    ERROR,
}

/**
 * The output devices this machine offers, and which one(s) playback should use.
 *
 * Android picks a route through `AudioManager`; a desktop picks a mixer or endpoint.
 * Supports primary output routing and multi-device playback for up to 3 simultaneous devices
 * (1 primary + up to 2 secondary devices) with independent per-device volume and delay compensation.
 */
internal object DesktopAudioDevices {

    /** Follows whatever the system calls the default. */
    const val SYSTEM_DEFAULT = ""

    /** Maximum simultaneous devices supported (1 primary + 2 secondary). */
    const val MAX_TOTAL_DEVICES = 3
    const val MAX_SECONDARY_DEVICES = 2

    private val persistence = DesktopPersistence()

    private val _selected = MutableStateFlow(persistence.string(KEY_DEVICE))

    /** The stored choice: primary device id, or blank for the system's own default. */
    val selected: StateFlow<String> = _selected

    private val _secondarySelected = MutableStateFlow(loadSecondaryDevices())

    /** Up to 2 secondary device IDs enabled for simultaneous playback. */
    val secondarySelected: StateFlow<Set<String>> = _secondarySelected

    private val _deviceVolumes = MutableStateFlow(loadDeviceVolumes())

    /** Per-device volume scaling: 0.0f to 1.0f. */
    val deviceVolumes: StateFlow<Map<String, Float>> = _deviceVolumes

    private val _deviceDelays = MutableStateFlow(loadDeviceDelays())

    /** Per-device delay compensation in milliseconds: 0ms to 500ms. */
    val deviceDelays: StateFlow<Map<String, Long>> = _deviceDelays

    private val _deviceStatuses = MutableStateFlow<Map<String, DeviceOutputStatus>>(emptyMap())

    /** Real-time status of each device output line. */
    val deviceStatuses: StateFlow<Map<String, DeviceOutputStatus>> = _deviceStatuses

    fun select(id: String) {
        persistence.saveString(KEY_DEVICE, id)
        _selected.value = id
        // A device chosen as primary cannot simultaneously be a secondary output
        if (id in _secondarySelected.value) {
            removeSecondary(id)
        }
    }

    fun isSecondary(id: String): Boolean = id in _secondarySelected.value

    fun toggleSecondary(id: String): Boolean {
        if (id == _selected.value) return false // Cannot add primary as secondary
        val current = _secondarySelected.value
        val updated = if (id in current) {
            current - id
        } else {
            if (current.size >= MAX_SECONDARY_DEVICES) return false
            current + id
        }
        _secondarySelected.value = updated
        saveSecondaryDevices(updated)
        return true
    }

    fun removeSecondary(id: String) {
        val updated = _secondarySelected.value - id
        _secondarySelected.value = updated
        saveSecondaryDevices(updated)
    }

    fun setDeviceVolume(id: String, volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        val updated = _deviceVolumes.value + (id to clamped)
        _deviceVolumes.value = updated
        saveDeviceVolumes(updated)
    }

    fun getDeviceVolume(id: String): Float = _deviceVolumes.value[id] ?: 1.0f

    fun setDeviceDelay(id: String, delayMs: Long) {
        val clamped = delayMs.coerceIn(0L, 500L)
        val updated = _deviceDelays.value + (id to clamped)
        _deviceDelays.value = updated
        saveDeviceDelays(updated)
    }

    fun getDeviceDelay(id: String): Long = _deviceDelays.value[id] ?: 0L

    fun setDeviceStatus(id: String, status: DeviceOutputStatus) {
        _deviceStatuses.update { it + (id to status) }
    }

    fun getDeviceStatus(id: String): DeviceOutputStatus =
        _deviceStatuses.value[id] ?: DeviceOutputStatus.DISCONNECTED

    private val _changes = MutableStateFlow(0)

    /** Bumped whenever the system's set of outputs changes; lists keyed on it re-enumerate. */
    val changes: StateFlow<Int> = _changes

    internal fun systemChanged() = _changes.update { it + 1 }

    /**
     * Every output that can actually play audio, newest enumeration each call.
     *
     * On Windows these are WASAPI endpoints keyed by endpoint id — what the native sink opens —
     * rather than Java Sound mixers, whose names only loosely match an endpoint and include
     * entries such as "Primary Sound Driver" that no endpoint answers to.
     */
    fun available(): List<DesktopAudioDevice> {
        if (DesktopPlatform.isWindows) {
            DesktopWindowsAudio.devices()?.let { endpoints ->
                adoptLegacyChoice(endpoints)
                return endpoints
            }
        }
        return runCatching {
            AudioSystem.getMixerInfo()
                .filter { info ->
                    runCatching {
                        AudioSystem.getMixer(info).isLineSupported(DataLine.Info(SourceDataLine::class.java, null))
                    }.getOrDefault(false)
                }
                .map { DesktopAudioDevice(it.name, it.name, it.description.orEmpty()) }
                .distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    /** A choice stored by mixer name before endpoint ids, moved onto the endpoint of that name. */
    private fun adoptLegacyChoice(endpoints: List<DesktopAudioDevice>) {
        val stored = _selected.value
        if (stored == SYSTEM_DEFAULT || endpoints.any { it.id == stored }) return
        endpoints.firstOrNull { it.name.equals(stored, ignoreCase = true) }?.let { select(it.id) }
    }

    /**
     * The mixer to open, or null for the system default.
     *
     * A stored device that is no longer present falls back to the default rather than failing —
     * headphones get unplugged, and that should not stop playback.
     */
    fun mixerFor(id: String): Mixer? {
        if (id == SYSTEM_DEFAULT) return null
        val targetName = available().firstOrNull { it.id == id }?.name ?: id
        return runCatching {
            val mixers = AudioSystem.getMixerInfo().mapNotNull { info ->
                runCatching { AudioSystem.getMixer(info) }.getOrNull()?.let { info to it }
            }.filter { (_, mixer) ->
                runCatching { mixer.isLineSupported(DataLine.Info(SourceDataLine::class.java, null)) }.getOrDefault(false)
            }
            // 1. Exact match on targetName or id
            mixers.firstOrNull { it.first.name.equals(targetName, ignoreCase = true) || it.first.name.equals(id, ignoreCase = true) }?.second
                // 2. Case-insensitive or substring match
                ?: mixers.firstOrNull {
                    it.first.name.contains(targetName, ignoreCase = true) || targetName.contains(it.first.name, ignoreCase = true)
                }?.second
        }.getOrNull()
    }

    /** What Settings shows for the stored choice. */
    fun label(): String {
        val stored = _selected.value
        val default = DesktopStrings["d_system_default", "System default"]
        val primaryLabel = if (stored == SYSTEM_DEFAULT) {
            default
        } else {
            available().firstOrNull { it.id == stored }?.name ?: default
        }
        val secondaryCount = _secondarySelected.value.size
        return if (secondaryCount > 0) {
            "$primaryLabel (+$secondaryCount output${if (secondaryCount > 1) "s" else ""})"
        } else {
            primaryLabel
        }
    }

    private fun loadSecondaryDevices(): Set<String> {
        val raw = persistence.string(KEY_SECONDARY_DEVICES, "")
        if (raw.isBlank()) return emptySet()
        return raw.split(";;;").filter { it.isNotBlank() }.take(MAX_SECONDARY_DEVICES).toSet()
    }

    private fun saveSecondaryDevices(devices: Set<String>) {
        persistence.saveString(KEY_SECONDARY_DEVICES, devices.joinToString(";;;"))
    }

    private fun loadDeviceVolumes(): Map<String, Float> {
        val raw = persistence.string(KEY_DEVICE_VOLUMES, "")
        if (raw.isBlank()) return emptyMap()
        return raw.split(";;;").mapNotNull { entry ->
            val parts = entry.split("=")
            if (parts.size == 2) {
                parts[0] to (parts[1].toFloatOrNull() ?: 1.0f)
            } else null
        }.toMap()
    }

    private fun saveDeviceVolumes(volumes: Map<String, Float>) {
        val encoded = volumes.entries.joinToString(";;;") { "${it.key}=${it.value}" }
        persistence.saveString(KEY_DEVICE_VOLUMES, encoded)
    }

    private fun loadDeviceDelays(): Map<String, Long> {
        val raw = persistence.string(KEY_DEVICE_DELAYS, "")
        if (raw.isBlank()) return emptyMap()
        return raw.split(";;;").mapNotNull { entry ->
            val parts = entry.split("=")
            if (parts.size == 2) {
                parts[0] to (parts[1].toLongOrNull() ?: 0L)
            } else null
        }.toMap()
    }

    private fun saveDeviceDelays(delays: Map<String, Long>) {
        val encoded = delays.entries.joinToString(";;;") { "${it.key}=${it.value}" }
        persistence.saveString(KEY_DEVICE_DELAYS, encoded)
    }

    private const val KEY_DEVICE = "audio_output_device"
    private const val KEY_SECONDARY_DEVICES = "audio_secondary_devices"
    private const val KEY_DEVICE_VOLUMES = "audio_device_volumes"
    private const val KEY_DEVICE_DELAYS = "audio_device_delays"
}
