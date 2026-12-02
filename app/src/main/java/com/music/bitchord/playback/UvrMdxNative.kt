package com.music.bitchord.playback

/** JNI adapter for sherpa-onnx's UVR MDX source-separation C API. */
internal object UvrMdxNative {
    init {
        System.loadLibrary("uvrxruntime")
        System.loadLibrary("sherpa-onnx-c-api")
        System.loadLibrary("bitchord_analysis")
    }

    external fun create(modelPath: String, threads: Int): Long
    external fun outputSampleRate(handle: Long): Int
    /** Returns interleaved stereo PCM for [stemIndex], or null if separation failed. */
    external fun separate(
        handle: Long,
        left: FloatArray,
        right: FloatArray,
        inputRate: Int,
        stemIndex: Int = 0,
    ): FloatArray?
    external fun destroy(handle: Long)
}
