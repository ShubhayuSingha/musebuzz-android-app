package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LyricLine(
    val type: String? = null,
    val text: String? = null,
    @SerialName("text_romanized") val textRomanized: String? = null,
    @SerialName("text_native") val textNative: String? = null,
    @SerialName("text_translation") val textTranslation: String? = null,
    val start: Double? = null,
    val end: Double? = null
)
