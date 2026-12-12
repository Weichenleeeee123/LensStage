package com.lensstage.app.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.Base64

internal data class ReviewSheet(val jpeg: ByteArray, val imageCode: String)
internal data class MeshReview(val finding: String, val suggestion: String)

/** Only direct vision models. The trial and Vertex chat proxies can discard image parts. */
internal fun reviewProvider(config: AiSettings): String? {
    if (config.llmKey.isBlank()) return null
    val url = URL(config.llmBase)
    if (url.port !in listOf(-1, 443) || url.path.trimEnd('/') !in listOf("", "/v1")) return null
    return when (url.host.lowercase()) {
        "api.deepseek.com" -> "DeepSeek".takeIf { config.vision == "deepseek-flash" }
        "api.openai.com" -> "OpenAI".takeIf {
            url.path.trimEnd('/') == "/v1" && config.vision in setOf("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini")
        }
        else -> null
    }
}

internal class MeshReviewClient(private val transport: AiTransport = ArkTransport) {
    // Deliberately accepts no director text, source, frame references, project paths or scene state.
    suspend fun evaluate(config: AiSettings, sheet: ReviewSheet): MeshReview = withContext(Dispatchers.Default) {
        val provider = requireNotNull(reviewProvider(config)) { "请先设置直连视觉模型" }
        require(sheet.imageCode.matches(Regex("[1-9][0-9]{5}")) && sheet.jpeg.isNotEmpty())
        val image = JSONObject().put("url", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(sheet.jpeg))
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", INSTRUCTIONS))
            .put(JSONObject().put("type", "image_url").put("image_url", image))
        val body = JSONObject()
            .put("model", config.vision)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("response_format", JSONObject().put("type", "json_object"))
            .put("max_tokens", 650)
            .put("temperature", .1)
        if (provider == "DeepSeek") body.put("thinking", JSONObject().put("type", "disabled"))
        val llm = AiSettings(base = config.llmBase, key = config.llmKey, vision = config.vision)
        val reply = withTimeoutOrNull(45_000) { transport.post(llm, "chat/completions", body) }
            ?: error("复核超时")
        val text = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        val result = JSONObject(text.trim().removePrefix("```json").removeSuffix("```").trim())
        check(result.optString("code") == sheet.imageCode) { "未能确认已读取白模图" }
        fun read(name: String, maximum: Int): String {
            val value = result.get(name)
            require(value is String && value.length <= maximum)
            return value.trim().replace(Regex("\\s+"), " ")
        }
        val finding = read("finding", 200)
        val suggestion = read("suggestion", 160)
        require(finding.isNotEmpty() && "```" !in suggestion)
        MeshReview(finding, suggestion)
    }

    private companion object {
        const val INSTRUCTIONS = """你是电影美术监制。四格依次是当前机位、正面、右侧、俯视。青色矩形是选中模型的包围框，
框内可能还有其他物件。只检查在多视角可核实的该模型局部结构缺陷，例如支承缺失、明显穿插、脱节。
不要把视角遮挡、白模材质、透视、投影或画幅裁切推断为缺陷。不要要求换风格、移动其他物件、改变机位或重建全场。
仅返回 JSON {"code":"抄写图顶 REVIEW 后六位数字","finding":"中文描述部位和证据，限100字","suggestion":"一条局部几何修复指令，限80字"}。
看不清、无法定位选中模型或无明确缺陷时在 finding 说明，suggestion 填空串。不要输出代码。"""
    }
}
