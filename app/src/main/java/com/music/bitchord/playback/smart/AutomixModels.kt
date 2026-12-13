package com.music.bitchord.playback.smart

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AutomixModelProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/**
 * Automix's ONNX models, fetched once from a GitHub release instead of riding
 * in every APK.
 *
 * Two profiles are supported:
 *  - [AutomixModelProfile.STANDARD_INT8]: ~32 MB quantized INT8 models (default).
 *  - [AutomixModelProfile.HIGH_PRECISION_FP16]: ~60 MB unquantized FP16 models.
 *
 * They are fetched the first time Automix is switched on — or at launch if it
 * already is — into `context.filesDir` under their plain filenames, keeping
 * existing INT8 installs intact without re-downloading.
 *
 * Until a usable profile is on disk the trackers simply find no model, and
 * Automix falls back to plain crossfades, exactly as it does for any other
 * analysis failure.
 */
object AutomixModels {

    enum class Role { BEAT, VOCALS }

    class Model(val fileName: String, val bytes: Long, val sha256: String)

    class ProfileBundle(
        val profile: AutomixModelProfile,
        val beat: Model,
        val vocals: Model,
    ) {
        val all: List<Model> = listOf(beat, vocals)
        val totalBytes: Long = beat.bytes + vocals.bytes

        fun model(role: Role): Model = when (role) {
            Role.BEAT -> beat
            Role.VOCALS -> vocals
        }
    }

    /**
     * The weights come from the latest app release, attached as
     * `model_<file>` so they list below the APKs. Every release must attach
     * the files under those names, or Automix cannot download them until one
     * does (the update checker only picks up `.apk` assets, so they never
     * confuse it). A copy is only kept if it matches the exact size and SHA-256
     * below, so new weights need a new app version, not just new assets. On
     * disk they keep the plain names.
     */
    private const val RELEASE_URL =
        "https://github.com/kushagrasinghx/BitChord/releases/latest/download/model_"

    val BEAT = Model(
        BeatTracker.MODEL_ASSET,
        23_138_816,
        "7801f9c1adfd5ff193f37ececa3320bf1fda1ddee2bf7de341cea4c25ffd0acd",
    )
    val VOCALS = Model(
        VocalTracker.MODEL_ASSET,
        9_054_206,
        "a2be987b55a29bc149d3a6ae99b08175d81f85ee292a8ea21f96c3a473bc94cb",
    )

    val BEAT_FP16 = Model(
        "beat_this_final0_fp16.onnx",
        42_455_129L,
        "0374887020b8641fb8f5ea86f1d67f3b500ba1abfb08fc9ec90ca556ed7822d7",
    )
    val VOCALS_FP16 = Model(
        "vocals_umxhq_fp16.onnx",
        17_831_293L,
        "a9432d57ac31256a5f697dcc61e61dc62cb18c34322d40eeb63f9f749996bd9a",
    )

    val STANDARD = ProfileBundle(AutomixModelProfile.STANDARD_INT8, BEAT, VOCALS)
    val HIGH_PRECISION = ProfileBundle(AutomixModelProfile.HIGH_PRECISION_FP16, BEAT_FP16, VOCALS_FP16)

    fun bundleFor(profile: AutomixModelProfile = AppSettings.automixModelProfile.value): ProfileBundle =
        when (profile) {
            AutomixModelProfile.STANDARD_INT8 -> STANDARD
            AutomixModelProfile.HIGH_PRECISION_FP16 -> HIGH_PRECISION
        }

    /** Both models together for the currently selected profile, for settings UI copy. */
    val totalBytes: Long
        get() = bundleFor().totalBytes

    sealed interface State {
        data object Ready : State
        /** Not on disk, and nothing fetching them: Automix is off, or has not asked yet. */
        data object Missing : State
        data class Downloading(val fraction: Float) : State
        data object Failed : State
    }

    private val _state = MutableStateFlow<State>(State.Missing)
    val state: StateFlow<State> = _state.asStateFlow()

    private const val TAG = "AutomixModels"

    /** After a failed fetch, how long an analysis pass waits before trying again on its own. */
    private const val RETRY_AFTER_MS = 2 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile private var filesDir: File? = null
    private var job: Job? = null
    private var downloadingProfile: AutomixModelProfile? = null
    private val failedAt = HashMap<AutomixModelProfile, Long>()

    /**
     * Called once at launch. Settles whether the selected profile's models are
     * already here and, whenever Automix is (or becomes) on without them — or
     * the user switches profiles while Automix is on — starts fetching.
     */
    fun install(context: Context) {
        synchronized(lock) {
            if (filesDir != null) return
            filesDir = context.applicationContext.filesDir
        }
        if (isProfileReady(AppSettings.automixModelProfile.value)) {
            _state.value = State.Ready
        }
        scope.launch {
            combine(
                AppSettings.smartFadeEnabled,
                AppSettings.automixModelProfile,
            ) { on, profile -> on to profile }
                .collect { (on, profile) ->
                    synchronized(lock) {
                        if (job?.isActive == true && downloadingProfile != profile) {
                            job?.cancel()
                            job = null
                            downloadingProfile = null
                        }
                        if (downloadingProfile != profile || job?.isActive != true) {
                            _state.value = if (isProfileReady(profile)) State.Ready else State.Missing
                        }
                    }
                    // Switching Automix on or picking a profile while Automix is active
                    // is the user asking for it now, so a prior failure does not hold
                    // this attempt back.
                    if (on && !isProfileReady(profile)) {
                        request(force = true, profile = profile)
                    }
                }
        }
    }

    fun isProfileReady(profile: AutomixModelProfile): Boolean =
        bundleFor(profile).all.all(::isPresent)

    fun hasAnyProfileReady(): Boolean =
        AutomixModelProfile.entries.any(::isProfileReady)

    /**
     * The path on disk for [role] under the active profile, falling back
     * temporarily to any other already-downloaded profile's equivalent model
     * while the preferred profile is still downloading.
     *
     * Throws [FileNotFoundException] when neither profile has [role] on disk,
     * and makes sure a fetch for the active profile is under way.
     */
    fun path(role: Role): String {
        if (filesDir == null) throw FileNotFoundException("AutomixModels.install was never called")
        val activeProfile = AppSettings.automixModelProfile.value
        val preferred = bundleFor(activeProfile).model(role)
        if (isPresent(preferred)) return fileFor(preferred)!!.absolutePath

        request(force = false, profile = activeProfile)

        for (other in AutomixModelProfile.entries) {
            if (other == activeProfile) continue
            val fallback = bundleFor(other).model(role)
            if (isPresent(fallback)) return fileFor(fallback)!!.absolutePath
        }
        throw FileNotFoundException("${preferred.fileName} has not been downloaded yet")
    }

    /**
     * The path of [model] on disk, for callers targeting a specific model
     * directly (such as instrumented benchmarks).
     */
    fun path(model: Model): String {
        val file = fileFor(model) ?: throw FileNotFoundException("AutomixModels.install was never called")
        if (isPresent(model)) return file.absolutePath
        val owningProfile = AutomixModelProfile.entries.firstOrNull { model in bundleFor(it).all }
            ?: AppSettings.automixModelProfile.value
        request(force = false, profile = owningProfile)
        throw FileNotFoundException("${model.fileName} has not been downloaded yet")
    }

    /** Settings' Download / Retry: fetch whatever is missing for [profile] now. */
    fun download(profile: AutomixModelProfile = AppSettings.automixModelProfile.value) =
        request(force = true, profile = profile)

    /**
     * Settings' Delete: removes [profile]'s models (and any half-finished
     * download) to free the space. Refused while a download for [profile] is
     * running.
     */
    fun delete(profile: AutomixModelProfile = AppSettings.automixModelProfile.value): Boolean {
        synchronized(lock) {
            if (job?.isActive == true && downloadingProfile == profile) return false
            for (model in bundleFor(profile).all) {
                fileFor(model)?.let { file ->
                    file.delete()
                    File(file.parentFile, "${model.fileName}.part").delete()
                }
            }
            failedAt.remove(profile)
            if (AppSettings.automixModelProfile.value == profile) {
                _state.value = State.Missing
            }
        }
        Log.i(TAG, "Automix models deleted for $profile")
        return true
    }

    private fun fileFor(model: Model): File? = filesDir?.let { File(it, model.fileName) }

    /**
     * A file of exactly the published size is taken as the model. Every copy
     * this class writes is checked against its SHA-256 before it is renamed
     * into place, and the copies older versions unpacked from the APK are the
     * same bytes; a copy cut short by a crash mid-unpack is the wrong size and
     * gets fetched again.
     */
    private fun isPresent(model: Model): Boolean = fileFor(model)?.length() == model.bytes

    private fun request(force: Boolean, profile: AutomixModelProfile = AppSettings.automixModelProfile.value) {
        synchronized(lock) {
            if (filesDir == null) return
            if (job?.isActive == true) {
                if (downloadingProfile == profile || !force) return
                job?.cancel()
                job = null
                downloadingProfile = null
            }
            if (isProfileReady(profile)) {
                if (AppSettings.automixModelProfile.value == profile) _state.value = State.Ready
                return
            }
            val lastFailure = failedAt[profile] ?: 0L
            if (!force && lastFailure != 0L && SystemClock.elapsedRealtime() - lastFailure < RETRY_AFTER_MS) {
                return
            }
            downloadingProfile = profile
            job = scope.launch { fetchMissing(profile) }
        }
    }

    private suspend fun fetchMissing(profile: AutomixModelProfile) {
        val bundle = bundleFor(profile)
        val missing = bundle.all.filterNot(::isPresent)
        if (missing.isEmpty()) {
            synchronized(lock) {
                failedAt.remove(profile)
                if (downloadingProfile == profile) downloadingProfile = null
            }
            if (AppSettings.automixModelProfile.value == profile) _state.value = State.Ready
            return
        }
        val total = missing.sumOf { it.bytes }.toFloat().coerceAtLeast(1f)
        var done = 0L
        if (AppSettings.automixModelProfile.value == profile) {
            _state.value = State.Downloading(0f)
        }
        try {
            for (model in missing) {
                currentCoroutineContext().ensureActive()
                fetch(model) { read ->
                    if (AppSettings.automixModelProfile.value == profile) {
                        _state.value = State.Downloading(((done + read) / total).coerceIn(0f, 1f))
                    }
                }
                done += model.bytes
            }
            synchronized(lock) {
                failedAt.remove(profile)
                if (downloadingProfile == profile) downloadingProfile = null
            }
            if (AppSettings.automixModelProfile.value == profile) {
                _state.value = State.Ready
            }
            Log.i(TAG, "Automix models ready ($profile)")
        } catch (cancel: CancellationException) {
            synchronized(lock) {
                if (downloadingProfile == profile) downloadingProfile = null
            }
            throw cancel
        } catch (e: Exception) {
            Log.w(TAG, "Automix model download failed ($profile)", e)
            synchronized(lock) {
                failedAt[profile] = SystemClock.elapsedRealtime()
                if (downloadingProfile == profile) downloadingProfile = null
            }
            if (AppSettings.automixModelProfile.value == profile) {
                _state.value = State.Failed
            }
        }
    }

    private suspend fun fetch(model: Model, progress: (Long) -> Unit) {
        val target = fileFor(model) ?: return
        val part = File(target.parentFile, "${model.fileName}.part")
        val url = RELEASE_URL + model.fileName
        val request = Request.Builder().url(url).build()
        Log.i(TAG, "Fetching $url")
        Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} for ${model.fileName}")
            val body = response.body ?: throw IOException("Empty body for ${model.fileName}")
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        read += n
                        if (read > model.bytes) throw IOException("${model.fileName} is larger than expected")
                        if (read - lastReport >= 256 * 1024) {
                            lastReport = read
                            progress(read)
                        }
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (read != model.bytes || hash != model.sha256) {
                part.delete()
                throw IOException("${model.fileName} failed verification ($read bytes, sha256 $hash)")
            }
        }
        if (!part.renameTo(target)) {
            part.delete()
            throw IOException("Could not move ${model.fileName} into place")
        }
        progress(model.bytes)
    }
}
