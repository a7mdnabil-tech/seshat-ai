package com.noshy.seshat.ui

/** أرقام عربية في الواجهة العربية: ١٢٣ بدل 123 */
object Ar {
    private val map = charArrayOf('٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩')

    fun digits(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (c in '0'..'9') map[c - '0'] else c)
        return sb.toString()
    }

    fun of(n: Int): String = digits(n.toString())
    fun of(n: Long): String = digits(n.toString())
}
