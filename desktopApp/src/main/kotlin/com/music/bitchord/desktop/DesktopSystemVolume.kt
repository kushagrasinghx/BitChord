package com.music.bitchord.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WinNT.HRESULT
import com.sun.jna.ptr.FloatByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Direct Windows Master System Volume and Mute control via CoreAudio COM APIs (IAudioEndpointVolume).
 */
internal object DesktopSystemVolume {

    private val _masterVolume = MutableStateFlow(0.5f)
    val masterVolume: StateFlow<Float> = _masterVolume.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private var initialized = false

    private val CLSID_MMDeviceEnumerator = Guid.GUID.fromString("{BCDE0395-E52F-467C-8E3D-C4579291692E}")
    private val IID_IMMDeviceEnumerator = Guid.GUID.fromString("{A95664D2-9614-4F35-A746-DE8DB63617E6}")
    private val IID_IAudioEndpointVolume = Guid.GUID.fromString("{5CDF2C82-841E-4546-9722-0CF74078229A}")

    init {
        refresh()
        if (DesktopPlatform.isWindows) {
            Thread({
                while (true) {
                    try {
                        Thread.sleep(200)
                        refresh()
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Throwable) {
                    }
                }
            }, "DesktopSystemVolume-Watcher").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                start()
            }
        }
    }

    private fun getEndpointVolume(): Pointer? {
        if (!DesktopPlatform.isWindows) return null
        return try {
            Ole32.INSTANCE.CoInitialize(null)
            val pEnumerator = PointerByReference()
            val hr = Ole32.INSTANCE.CoCreateInstance(
                CLSID_MMDeviceEnumerator,
                null,
                1, // CLSCTX_INPROC_SERVER
                IID_IMMDeviceEnumerator,
                pEnumerator,
            )
            if (hr.toInt() != 0 || pEnumerator.value == null) return null
            val enumerator = pEnumerator.value
            val vtable = enumerator.getPointer(0)

            // IMMDeviceEnumerator::GetDefaultAudioEndpoint(eRender=0, eMultimedia=1, out ppDevice) -> index 4
            val getDefaultAudioEndpointPtr = vtable.getPointer(4L * Native.POINTER_SIZE)
            val pDevice = PointerByReference()
            val hrDev = com.sun.jna.Function.getFunction(getDefaultAudioEndpointPtr)
                .invoke(HRESULT::class.java, arrayOf(enumerator, 0, 1, pDevice)) as HRESULT
            if (hrDev.toInt() != 0 || pDevice.value == null) return null

            val device = pDevice.value
            val devVtable = device.getPointer(0)

            // IMMDevice::Activate(&IID_IAudioEndpointVolume, CLSCTX_ALL=23, NULL, out ppInterface) -> index 3
            val activatePtr = devVtable.getPointer(3L * Native.POINTER_SIZE)
            val pEndpoint = PointerByReference()
            val hrAct = com.sun.jna.Function.getFunction(activatePtr)
                .invoke(HRESULT::class.java, arrayOf(device, IID_IAudioEndpointVolume.pointer, 23, null, pEndpoint)) as HRESULT
            if (hrAct.toInt() != 0 || pEndpoint.value == null) return null

            pEndpoint.value
        } catch (_: Throwable) {
            null
        }
    }

    fun refresh() {
        if (!DesktopPlatform.isWindows) return
        val endpoint = getEndpointVolume() ?: return
        try {
            val vtable = endpoint.getPointer(0)

            // GetMasterVolumeLevelScalar -> vtable index 9
            val getVolPtr = vtable.getPointer(9L * Native.POINTER_SIZE)
            val volRef = FloatByReference()
            com.sun.jna.Function.getFunction(getVolPtr).invoke(HRESULT::class.java, arrayOf(endpoint, volRef))
            _masterVolume.value = volRef.value.coerceIn(0f, 1f)

            // GetMute -> vtable index 15
            val getMutePtr = vtable.getPointer(15L * Native.POINTER_SIZE)
            val muteRef = IntByReference()
            com.sun.jna.Function.getFunction(getMutePtr).invoke(HRESULT::class.java, arrayOf(endpoint, muteRef))
            _isMuted.value = muteRef.value != 0
            initialized = true
        } catch (_: Throwable) {
        }
    }

    fun setVolume(level: Float) {
        if (!DesktopPlatform.isWindows) return
        val clamped = level.coerceIn(0f, 1f)
        _masterVolume.value = clamped
        val endpoint = getEndpointVolume() ?: return
        try {
            val vtable = endpoint.getPointer(0)
            // SetMasterVolumeLevelScalar -> vtable index 7
            val setVolPtr = vtable.getPointer(7L * Native.POINTER_SIZE)
            com.sun.jna.Function.getFunction(setVolPtr).invoke(HRESULT::class.java, arrayOf(endpoint, clamped, null))
        } catch (_: Throwable) {
        }
    }

    fun setMute(mute: Boolean) {
        if (!DesktopPlatform.isWindows) return
        _isMuted.value = mute
        val endpoint = getEndpointVolume() ?: return
        try {
            val vtable = endpoint.getPointer(0)
            // SetMute -> vtable index 14
            val setMutePtr = vtable.getPointer(14L * Native.POINTER_SIZE)
            com.sun.jna.Function.getFunction(setMutePtr).invoke(HRESULT::class.java, arrayOf(endpoint, if (mute) 1 else 0, null))
        } catch (_: Throwable) {
        }
    }

    fun toggleMute() {
        setMute(!_isMuted.value)
    }
}
