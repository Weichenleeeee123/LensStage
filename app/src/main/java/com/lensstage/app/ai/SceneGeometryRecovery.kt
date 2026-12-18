package com.lensstage.app.ai

import com.lensstage.app.domain.V3
import kotlin.math.abs

/** Local salvage for scene props only. Emit fresh source and send it through the full validator. */
internal object SceneGeometryRecovery {
    private const val NUMBER = """(?:\d+(?:\.\d*)?|\.\d+)"""
    private val layer = Regex(
        """material\(($NUMBER),($NUMBER),($NUMBER)\)\{(?:translate\(0(?:\.0+)?,($NUMBER),0(?:\.0+)?\)\{)?(?:rounded_)?box\(($NUMBER),($NUMBER),($NUMBER)(?:,$NUMBER)?\)\}(\}?)"""
    )
    private val uprightCylinder = Regex(
        """translate\(\s*(-?$NUMBER)\s*,\s*0(?:\.0+)?\s*,\s*(-?$NUMBER)\s*\)\s*\{\s*cylinder\(\s*($NUMBER)\s*,\s*($NUMBER)\s*(?:,\s*\d+\s*)?\)\s*\}"""
    )
    private val uprightBox = Regex(
        """translate\(\s*(-?$NUMBER)\s*,\s*0(?:\.0+)?\s*,\s*(-?$NUMBER)\s*\)\s*\{\s*(?:rounded_)?box\(\s*($NUMBER)\s*,\s*($NUMBER)\s*,\s*($NUMBER)(?:\s*,\s*$NUMBER)?\s*\)\s*\}"""
    )

    private data class Course(val color: String, val w: Float, val h: Float, val d: Float)
    private fun Float.decimal() = toString().toBigDecimal().toPlainString()

    fun candidate(code: String, size: V3, truncated: Boolean): String? {
        if (code.length > 64000 || Regex("""\b(join|part|floating)\b""").containsMatchIn(code)) return null
        if (!truncated && "grounded" in code && "rotate(" !in code && "scale(" !in code) {
            // A group grounded as a whole raises its caps/rails if the generator placed
            // each upright's center at y=0 (whether cylinder or box posts inside or outside along).
            val cylPosts = uprightCylinder.findAll(code).mapNotNull { m ->
                val h = m.groupValues[4].toFloat()
                val r = m.groupValues[3].toFloat()
                if (h > r * 3f && h in size.y * .45f..size.y * 1.1f) Triple(m, h, m.groupValues[1] to m.groupValues[2]) else null
            }
            val boxPosts = uprightBox.findAll(code).mapNotNull { m ->
                val w = m.groupValues[3].toFloat()
                val h = m.groupValues[4].toFloat()
                val d = m.groupValues[5].toFloat()
                if (h > maxOf(w, d) * 2.5f && h in size.y * .45f..size.y * 1.1f) Triple(m, h, m.groupValues[1] to m.groupValues[2]) else null
            }
            val posts = (cylPosts + boxPosts).sortedBy { it.first.range.first }.toList()
            val minCount = if ("along(" in code) 1 else 2
            if (posts.size in minCount..24) {
                val fixed = StringBuilder(code)
                for ((m, height, coords) in posts.asReversed()) {
                    val (x, z) = coords
                    val geometry = m.value.substringAfter('{')
                    fixed.replace(m.range.first, m.range.last + 1,
                        "translate($x,${(height / 2f).decimal()},$z){$geometry")
                }
                return fixed.toString()
            }
        }
        // Accept only a contiguous run of centred, full-footprint horizontal courses.
        // Never execute an incomplete response or copy unparsed expressions into the result.
        val clean = code.filterNot(Char::isWhitespace)
        val pieces = mutableListOf<Course>()
        var next = 0
        var height = 0f
        var lastY = 0f
        while (pieces.size < 24 && height < size.y*1.03f) {
            val m = layer.matchAt(clean,next) ?: break
            val g = m.groupValues
            if (g[4].isEmpty() != g[8].isEmpty()) break
            val y = g[4].toFloatOrNull() ?: height
            val w = g[5].toFloat()
            val h = g[6].toFloat()
            val d = g[7].toFloat()
            if (y < lastY || w !in size.x*.6f..size.x*1.25f || d !in size.z*.6f..size.z*1.25f ||
                h !in .004f..size.y || height+h > size.y*1.35f) break
            pieces += Course("${g[1]},${g[2]},${g[3]}",w,h,d)
            lastY = y
            height += h
            next = m.range.last+1
        }
        if (pieces.size < 3 || height < size.y*.74f || pieces.map { it.w to it.d }.distinct().size < 2) return null
        if (next != clean.length && (!truncated || !clean.startsWith("material(",next))) return null
        // Repeated copies of the same course would produce coincident seams.
        val compact = mutableListOf<Course>()
        for (p in pieces) {
            val prior = compact.lastOrNull()
            if (prior != null && abs(prior.w-p.w) < .002f && abs(prior.d-p.d) < .002f &&
                prior.color == p.color) {
                compact[compact.lastIndex] = prior.copy(h=prior.h+p.h)
            } else compact += p
        }
        val sx = size.x/pieces.maxOf { it.w }
        val sz = size.z/pieces.maxOf { it.d }
        return buildString {
            appendLine("// 按已生成截面恢复的场景简模")
            appendLine("stack(0) {")
            for (p in compact) {
                val y = p.h*size.y/height
                val bevel = minOf(.014f,y*.16f)
                appendLine("material(${p.color}) { rounded_box(${(p.w*sx).decimal()},${y.decimal()},${(p.d*sz).decimal()},${bevel.decimal()}) }")
            }
            appendLine("}")
        }
    }
}
