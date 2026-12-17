package com.lensstage.app.ai

import com.lensstage.app.domain.CodeCadException
import org.json.JSONObject

/** A repair can only edit the source in the current request. Never interpret a file path. */
internal object MeshRepair {
    private val trailingWrapper = Regex("""(?i)</[a-z][a-z0-9_-]*>$""")

    fun source(raw: String): String {
        val text = raw.trim().replace(trailingWrapper, "").trim()
        if (!text.startsWith("```")) return text
        val body = text.substringAfter('\n', text).substringBeforeLast("```")
        return body.trim().replace(trailingWrapper, "").trim()
    }

    fun apply(base: String, response: String): String {
        if (!response.startsWith("{")) return response
        val obj = try { JSONObject(response) } catch (_: org.json.JSONException) {
            throw CodeCadException("局部修复 JSON 无效，请返回完整 DSL")
        }
        val old = obj.opt("find") as? String
        val replacement = obj.opt("replace") as? String
        if (old.isNullOrBlank() || replacement.isNullOrBlank() || old == replacement ||
            !base.contains(old) || base.indexOf(old) != base.lastIndexOf(old)) {
            throw CodeCadException("局部修复须唯一匹配原文且替换内容有效，请带上相邻代码或返回完整 DSL")
        }
        return base.replaceFirst(old, replacement)
    }

    fun location(code: String, line: Int): String {
        if (line <= 0) return ""
        val lines = code.lines()
        return (maxOf(1,line-2)..minOf(lines.size,line+2)).joinToString("\n") {
            "$it | ${lines[it-1].take(180)}"
        }
    }
}
