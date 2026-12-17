package com.museai.container

/**
 * Parser angka token dari teks Muse seperti "28B tokens left", "1.2M", "950K", "12,345".
 * Hanya angka; tidak menyentuh token/kredensial.
 */
object TokenAmount {
    fun parse(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val match = Regex("(\\d+(?:[.,]\\d+)?)\\s*([KMB])?", RegexOption.IGNORE_CASE).find(text) ?: return null
        val rawNumber = match.groupValues.getOrNull(1) ?: return null
        val numberText = when {
            rawNumber.contains('.') -> rawNumber
            rawNumber.contains(',') -> {
                val parts = rawNumber.split(',')
                if (parts.drop(1).all { it.length == 3 }) parts.joinToString("") else parts.joinToString(".")
            }
            else -> rawNumber
        }
        val base = numberText.toDoubleOrNull() ?: return null
        if (base < 0) return null
        val multiplier = when (match.groupValues.getOrNull(2)?.uppercase()) {
            "K" -> 1_000.0
            "M" -> 1_000_000.0
            "B" -> 1_000_000_000.0
            else -> 1.0
        }
        val value = base * multiplier
        if (value > Long.MAX_VALUE.toDouble()) return null
        return value.toLong()
    }

    fun format(value: Long?): String {
        if (value == null || value < 0) return "-"
        return when {
            value >= 1_000_000_000L -> trimZero(value / 1_000_000_000.0) + "B"
            value >= 1_000_000L -> trimZero(value / 1_000_000.0) + "M"
            value >= 1_000L -> trimZero(value / 1_000.0) + "K"
            else -> value.toString()
        }
    }

    private fun trimZero(v: Double): String {
        val s = String.format(java.util.Locale.US, "%.1f", v)
        return s.removeSuffix(".0").trimEnd('.')
    }
}