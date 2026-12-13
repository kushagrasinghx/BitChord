package com.music.bitchord.data.settings

/** Weight precision profile used by Automix (Beat This! + Open-Unmix). */
enum class AutomixModelProfile {
    /** Quantized INT8 weights (~32 MB total): default, lowest RAM and download size. */
    STANDARD_INT8,

    /** Half-precision FP16 weights (~60 MB total): unquantized weights for higher fidelity. */
    HIGH_PRECISION_FP16,
}
