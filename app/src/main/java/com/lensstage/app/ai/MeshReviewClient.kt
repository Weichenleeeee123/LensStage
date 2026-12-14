package com.lensstage.app.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.Base64

data class ReviewSheet(val jpeg: ByteArray, val imageCode: String)
internal data class MeshReview(val finding: String, val suggestion: String)
internal data class ScoredMeshReview(
    val score: Float,
    val intent: Int,
    val geometry: Int,
    val finding: String,
    val suggestion: String
)

private const val REVIEW_MODEL = "deepseek-flash"

/** Manual review uses the official LLM key only, never a fallback or media key. */
internal fun reviewProvider(config: AiSettings): String? {
    if (config.llmKey.isBlank() || config.vision !in setOf("deepseek-chat", REVIEW_MODEL, "deepseek-v4-pro")) return null
    val url = URL(config.llmBase)
    if (!url.host.equals("api.deepseek.com", ignoreCase = true) || url.port !in listOf(-1, 443) ||
        url.path.trimEnd('/') !in listOf("", "/v1")) return null
    return REVIEW_MODEL
}

internal fun shouldTriggerAutoRepair(review: ScoredMeshReview): Boolean =
    review.suggestion.isNotBlank() && (review.score < 82f || review.geometry < 72)

internal fun shouldAcceptRepair(before: ScoredMeshReview, after: ScoredMeshReview): Boolean =
    after.score >= before.score + 5f && after.intent >= before.intent && after.geometry >= before.geometry

internal class MeshReviewClient(private val transport: AiTransport = ArkTransport) {
    // Deliberately accepts no director text, source, frame references, project paths or scene state.
    suspend fun evaluate(config: AiSettings, sheet: ReviewSheet): MeshReview = withContext(Dispatchers.Default) {
        val result = requestReview(config, sheet, INSTRUCTIONS)
        val finding = readText(result, "finding", 200)
        val suggestion = readText(result, "suggestion", 160)
        require(finding.isNotEmpty() && "```" !in suggestion)
        MeshReview(finding, suggestion)
    }

    suspend fun evaluateScored(
        config: AiSettings,
        sheet: ReviewSheet,
        subjectHint: String = ""
    ): ScoredMeshReview = withContext(Dispatchers.Default) {
        val prompt = if (subjectHint.isBlank()) SCORED_INSTRUCTIONS else "$SCORED_INSTRUCTIONS\n导演目标：${subjectHint.take(240)}"
        val result = requestReview(config, sheet, prompt)
        val intent = result.optInt("intent", 70).coerceIn(0, 100)
        val geometry = result.optInt("geometry", 70).coerceIn(0, 100)
        val composition = result.optInt("composition", (intent + geometry) / 2).coerceIn(0, 100)
        val readability = result.optInt("readability", (intent + geometry) / 2).coerceIn(0, 100)
        val rawScore = result.optDouble("score", Double.NaN).toFloat()
        val score = if (rawScore.isFinite()) rawScore.coerceIn(0f, 100f)
        else intent * .35f + geometry * .35f + composition * .15f + readability * .15f
        val finding = readText(result, "finding", 220)
        val suggestion = readText(result, "suggestion", 200)
        require(finding.isNotEmpty() && "```" !in suggestion)
        ScoredMeshReview(score, intent, geometry, finding, suggestion)
    }

    private suspend fun requestReview(config: AiSettings, sheet: ReviewSheet, instructions: String): JSONObject {
        val model = requireNotNull(reviewProvider(config)) { "请先设置直连视觉模型" }
        require(sheet.imageCode.matches(Regex("[1-9][0-9]{5}")) && sheet.jpeg.isNotEmpty())
        val image = JSONObject().put("url", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(sheet.jpeg))
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", instructions))
            .put(JSONObject().put("type", "image_url").put("image_url", image))
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("response_format", JSONObject().put("type", "json_object"))
            .put("max_tokens", 700)
            .put("temperature", .1)
            .put("thinking", JSONObject().put("type", "disabled"))
        val llm = AiSettings(base = config.llmBase, key = config.llmKey, vision = model)
        val reply = withTimeoutOrNull(45_000) { transport.post(llm, "chat/completions", body) }
            ?: error("复核超时")
        val text = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        val result = JSONObject(text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
        check(result.optString("code") == sheet.imageCode) { "未能确认已读取白模图" }
        return result
    }

    private fun readText(result: JSONObject, name: String, maximum: Int): String {
        val value = result.get(name)
        require(value is String && value.length <= maximum)
        return value.trim().replace(Regex("\\s+"), " ")
    }

    private companion object {
        const val INSTRUCTIONS = """你是电影美术监制。四格依次是当前机位、正面、右侧、俯视。青色矩形是选中模型的包围框，
框内可能还有其他物件。只检查在多视角可核实的该模型局部结构缺陷，例如支承缺失、明显穿插、脱节。
不要把视角遮挡、白模材质、透视、投影或画幅裁切推断为缺陷。不要要求换风格、移动其他物件、改变机位或重建全场。
仅返回 JSON {"code":"抄写图顶 REVIEW 后六位数字","finding":"中文描述部位和证据，限100字","suggestion":"一条局部几何修复指令，限80字"}。
看不清、无法定位选中模型或无明确缺陷时在 finding 说明，suggestion 填空串。不要输出代码。"""

        const val SCORED_INSTRUCTIONS = """你是电影美术监制。四格依次是 CAMERA 35mm 3/4 视角、FRONT +Z、RIGHT +X、TOP +Y。
评估重点：主体部件数量/朝向/比例是否符合目标、相邻零件连接是否紧实、是否存在悬空、穿模、错位或倒置。
仅返回严格 JSON {"code":"抄写图顶 REVIEW 后六位数字","intent":0..100,"geometry":0..100,"composition":0..100,"readability":0..100,"finding":"中文具体结构问题描述，限120字","suggestion":"仅修复几何缺陷的精确可执行中文指令，限160字；若已优秀无须改动填空串"}。不要输出代码。"""
    }
}
