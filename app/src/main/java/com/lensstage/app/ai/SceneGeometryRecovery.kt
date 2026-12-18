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

    /**
     * Extracts complete top-level brace blocks from a truncated hero response before any
     * runaway repetition loop, returning candidate scripts in descending prefix length so
     * the caller can keep the richest prefix that passes full strict compilation.
     */
    fun salvageTruncatedHero(code: String, size: V3): List<String> {
        if (code.length > 64000 || Regex("""\b(join|part|floating)\b""").containsMatchIn(code)) {
            return emptyList()
        }
        val blocks = splitTopLevelBlocks(code)
        if (blocks.size < 6) return emptyList()
        val numPattern = Regex("""(?<![a-zA-Z_])-?(?:\d+(?:\.\d*)?|\.\d+)""")
        val wsPattern = Regex("""\s+""")
        val signatures = blocks.map { block ->
            numPattern.replace(wsPattern.replace(block, ""), "#")
        }
        val limit = minOf(blocks.size, 48)
        var cut = minOf(blocks.size, 28)
        for (i in 5 until limit) {
            val window = signatures.subList(i - 5, i + 1)
            val hasDenseRepeat = window.groupingBy { it }.eachCount().values.any { it >= 4 }
            val hasAlternatingLoop = signatures[i] == signatures[i - 2] &&
                signatures[i - 1] == signatures[i - 3] &&
                signatures[i] != signatures[i - 1]
            if (hasDenseRepeat || hasAlternatingLoop) {
                cut = maxOf(4, i - 3)
                break
            }
        }
        val minKeep = maxOf(4, cut - 4)
        return (cut downTo minKeep).map { end ->
            blocks.subList(0, end).joinToString("\n")
        }
    }

    private fun splitTopLevelBlocks(code: String): List<String> {
        val raw = mutableListOf<String>()
        var depth = 0
        var inString = false
        var escape = false
        var inComment = false
        var start = 0
        var i = 0
        while (i < code.length) {
            val ch = code[i]
            if (inComment) {
                if (ch == '\n') {
                    inComment = false
                    if (depth == 0) start = i + 1
                }
                i++
                continue
            }
            if (inString) {
                if (escape) {
                    escape = false
                } else if (ch == '\\') {
                    escape = true
                } else if (ch == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (ch == '/' && i + 1 < code.length && code[i + 1] == '/') {
                inComment = true
                i += 2
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (depth > 0) {
                    depth--
                    if (depth == 0) {
                        val block = code.substring(start, i + 1).trim()
                        if (block.isNotEmpty()) raw += block
                        start = i + 1
                    }
                }
                '\n', ';' -> if (depth == 0) {
                    val stmt = code.substring(start, i).trim()
                    if (stmt.isNotEmpty() && !startsBlockNext(code, i + 1)) {
                        raw += stmt
                        start = i + 1
                    }
                }
            }
            i++
        }
        val merged = mutableListOf<String>()
        var pendingMaterial: String? = null
        val standaloneMat = Regex("""^material\([^)]*\)$""")
        for (item in raw) {
            if (standaloneMat.matches(item)) {
                pendingMaterial = if (pendingMaterial == null) item else "$pendingMaterial\n$item"
            } else if (pendingMaterial != null) {
                merged += "$pendingMaterial\n$item"
                pendingMaterial = null
            } else {
                merged += item
            }
        }
        return merged
    }

    private fun startsBlockNext(code: String, fromIndex: Int): Boolean {
        var j = fromIndex
        while (j < code.length && code[j].isWhitespace()) j++
        return j < code.length && code[j] == '{'
    }
}
