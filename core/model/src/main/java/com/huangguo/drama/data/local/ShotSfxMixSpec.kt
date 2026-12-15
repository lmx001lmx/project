package com.huangguo.drama.data.local

import kotlinx.serialization.Serializable

@Serializable
data class ShotSfxMixSpec(
    val sfxOffsetMs: Long = 0L,
    val sfxGain: Float = 0.85f
)
