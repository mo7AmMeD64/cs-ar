package com.dulo

/** قارئ صغير لعرض فيديو H.264 من SPS داخل قطعة MPEG-TS. */
object H264 {
    fun width(ts: ByteArray): Int {
        // تجميع حمولة حزم TS حتى لا ينقطع SPS بين حزمتين
        val data = java.io.ByteArrayOutputStream()
        var p = 0
        while (p + 188 <= ts.size) {
            if (ts[p] != 0x47.toByte()) { p++; continue }
            val control = (ts[p + 3].toInt() shr 4) and 3
            var start = p + 4
            if (control and 2 != 0) start += 1 + (ts[p + 4].toInt() and 0xff)
            val pid = ((ts[p + 1].toInt() and 0x1f) shl 8) or (ts[p + 2].toInt() and 0xff)
            if (control and 1 != 0 && pid > 31 && start < p + 188) data.write(ts, start, p + 188 - start)
            p += 188
        }
        val b = data.toByteArray()
        for (i in 0 until b.size - 8) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1 && (b[i + 3].toInt() and 0x9f) == 7) {
                val width = runCatching { sps(b.copyOfRange(i + 4, minOf(i + 100, b.size))) }.getOrDefault(0)
                if (width in 200..4096) return width
            }
        }
        return 0
    }

    private fun sps(raw: ByteArray): Int {
        val clean = java.io.ByteArrayOutputStream()
        for (i in raw.indices) {
            val escape = i >= 2 && raw[i].toInt() == 3 && raw[i - 1].toInt() == 0 && raw[i - 2].toInt() == 0
            if (!escape) clean.write(raw[i].toInt())
        }
        val d = clean.toByteArray()
        var pos = 0
        fun bit(): Int = ((d[pos / 8].toInt() shr (7 - pos % 8)) and 1).also { pos++ }
        fun bits(n: Int): Int { var v = 0; repeat(n) { v = (v shl 1) or bit() }; return v }
        fun ue(): Int { var zeros = 0; while (bit() == 0 && zeros < 31) zeros++; return (1 shl zeros) - 1 + bits(zeros) }
        fun se(): Int { val v = ue(); return if (v % 2 == 0) -(v / 2) else (v + 1) / 2 }

        val profile = bits(8)
        bits(16)
        ue()
        var chroma = 1
        if (profile in listOf(100, 110, 122, 244, 44, 83, 86, 118, 128)) {
            chroma = ue()
            if (chroma == 3) bit()
            ue(); ue(); bit()
            if (bit() == 1) {
                repeat(if (chroma == 3) 12 else 8) { list ->
                    if (bit() == 1) {
                        var last = 8
                        var next = 8
                        repeat(if (list < 6) 16 else 64) {
                            if (next != 0) next = (last + se() + 256) % 256
                            if (next != 0) last = next
                        }
                    }
                }
            }
        }
        ue()
        val order = ue()
        if (order == 0) ue() else if (order == 1) {
            bit(); se(); se()
            repeat(ue()) { se() }
        }
        ue(); bit()
        val widthInMbs = ue() + 1
        ue()
        if (bit() == 0) bit()
        bit()
        var crop = 0
        if (bit() == 1) {
            val left = ue()
            val right = ue()
            crop = (left + right) * (if (chroma == 0 || chroma == 3) 1 else 2)
        }
        return widthInMbs * 16 - crop
    }
}
