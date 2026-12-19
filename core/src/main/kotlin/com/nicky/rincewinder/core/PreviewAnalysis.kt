package com.nicky.rincewinder.core

/**
 * Rozbor vloženého JPEG z ARW pro prohlížeč (překryvy OSTROST a PŘEPALY, histogram).
 * Pracuje nad pixely ARGB (`Bitmap.getPixels`), bez Androidu, aby šel testovat na PC.
 *
 * Omezení (Odvozeno): vložený náhled je zmenšený a doostřený tělem, takže mapa ostrosti ukazuje,
 * KDE je snímek nejostřejší, ne absolutní ostrost. Přepaly jsou přepaly JPEG náhledu (PRV),
 * RAW mívá v jasech ještě rezervu.
 */
object PreviewAnalysis {
    const val CLIP_HI = 252
    const val CLIP_LO = 3

    /** Jas 0–255 (váhy Rec. 709 v celých číslech). */
    fun luma(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (54 * r + 183 * g + 19 * b) shr 8
    }

    /** Histogram jasu, 256 košů. */
    fun histogram(argb: IntArray): IntArray {
        val h = IntArray(256)
        for (p in argb) h[luma(p)]++
        return h
    }

    /**
     * Maska ořezu: 1 = přepal (kterýkoli kanál ≥ [hi]), 2 = slitá černá (všechny kanály ≤ [lo]), 0 = nic.
     */
    fun clipMask(argb: IntArray, hi: Int = CLIP_HI, lo: Int = CLIP_LO): ByteArray {
        val m = ByteArray(argb.size)
        for (i in argb.indices) {
            val p = argb[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            m[i] = when {
                r >= hi || g >= hi || b >= hi -> 1
                r <= lo && g <= lo && b <= lo -> 2
                else -> 0
            }
        }
        return m
    }

    data class ClipStats(val highFraction: Double, val lowFraction: Double)

    fun clipStats(mask: ByteArray): ClipStats {
        if (mask.isEmpty()) return ClipStats(0.0, 0.0)
        var hi = 0; var lo = 0
        for (v in mask) { if (v.toInt() == 1) hi++ else if (v.toInt() == 2) lo++ }
        return ClipStats(hi.toDouble() / mask.size, lo.toDouble() / mask.size)
    }

    /**
     * Velikost gradientu jasu (Sobel), ořízlá na 0–1023. Okraj obrazu = 0.
     */
    fun gradient(argb: IntArray, w: Int, h: Int): IntArray {
        require(argb.size == w * h) { "rozměr nesedí" }
        val y = IntArray(argb.size) { luma(argb[it]) }
        val g = IntArray(argb.size)
        if (w < 3 || h < 3) return g
        for (row in 1 until h - 1) {
            val o = row * w
            for (x in 1 until w - 1) {
                val i = o + x
                val tl = y[i - w - 1]; val t = y[i - w]; val tr = y[i - w + 1]
                val l = y[i - 1]; val r = y[i + 1]
                val bl = y[i + w - 1]; val b = y[i + w]; val br = y[i + w + 1]
                val gx = (tr + 2 * r + br) - (tl + 2 * l + bl)
                val gy = (bl + 2 * b + br) - (tl + 2 * t + tr)
                // |gx| + |gy| je rychlejší než odmocnina a pro práh stačí
                g[i] = minOf(1023, kotlin.math.abs(gx) + kotlin.math.abs(gy))
            }
        }
        return g
    }

    /**
     * Maska nejostřejších hran: horních [topFraction] gradientů, ale ne slabších než [minMagnitude]
     * (na měkkém snímku bez hran se nemá rozsvítit šum). Vrací masku a použitý práh.
     */
    fun edgeMask(argb: IntArray, w: Int, h: Int, topFraction: Double = 0.03, minMagnitude: Int = 96): Pair<BooleanArray, Int> {
        val g = gradient(argb, w, h)
        val hist = IntArray(1024)
        for (v in g) hist[v]++
        val want = (g.size * topFraction).toLong().coerceAtLeast(1)
        var acc = 0L
        var thr = 1023
        while (thr > 0) { acc += hist[thr]; if (acc >= want) break; thr-- }
        val t = maxOf(thr, minMagnitude)
        return BooleanArray(g.size) { g[it] >= t } to t
    }

    /**
     * Těžiště ostrosti: kde v obraze leží nejvíc nejostřejších hran, ve zlomcích šířky a výšky (0–1), nebo null.
     * Prohlížeč podle něj nabídne 1:1 výřez (jako SAITO 1:1 / 1:1 CHECK ve foťáku).
     */
    fun sharpestPoint(mask: BooleanArray, w: Int, h: Int, cells: Int = 8): Pair<Double, Double>? {
        if (mask.isEmpty() || w <= 0 || h <= 0) return null
        val cw = maxOf(1, w / cells); val ch = maxOf(1, h / cells)
        val nx = (w + cw - 1) / cw; val ny = (h + ch - 1) / ch
        val count = IntArray(nx * ny)
        for (row in 0 until h) for (x in 0 until w) if (mask[row * w + x]) count[(row / ch) * nx + x / cw]++
        val best = count.indices.maxByOrNull { count[it] } ?: return null
        if (count[best] == 0) return null
        val cx = best % nx; val cy = best / nx
        return ((cx + 0.5) * cw / w).coerceIn(0.0, 1.0) to ((cy + 0.5) * ch / h).coerceIn(0.0, 1.0)
    }
}
