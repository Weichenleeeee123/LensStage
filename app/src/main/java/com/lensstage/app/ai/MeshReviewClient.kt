package com.lensstage.app.ai

import com.lensstage.app.domain.BuildRole
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.PropUpdate
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.propBounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.Base64
import java.util.Locale
import kotlin.math.abs

data class ReviewSheet(val jpeg: ByteArray, val imageCode: String)
internal data class MeshReview(val finding: String, val suggestion: String)
internal data class ScoredMeshReview(
    val score: Float,
    val intent: Int,
    val geometry: Int,
    val finding: String,
    val suggestion: String
)
internal data class LayoutReviewResult(
    val score: Float,
    val finding: String,
    val updates: List<PropUpdate>
)

private const val REVIEW_MODEL = "deepseek-flash"
private const val PROXY_REVIEW_MODEL = "gemini-3-flash-preview"

/** Manual review uses official DeepSeek direct key, official LensStage Trial, or configured Vertex proxy. */
internal fun reviewProvider(config: AiSettings): String? {
    if (config.llmKey.isNotBlank()) {
        if (config.vision !in setOf("deepseek-chat", REVIEW_MODEL, "deepseek-v4-pro")) return null
        val url = URL(config.llmBase)
        if (!url.host.equals("api.deepseek.com", ignoreCase = true) || url.port !in listOf(-1, 443) ||
            url.path.trimEnd('/') !in listOf("", "/v1")) return null
        return REVIEW_MODEL
    }
    return PROXY_REVIEW_MODEL.takeIf {
        (config.canUseTrialLlm && config.activeTrialBase == DEFAULT_TRIAL_BASE) || config.canUseProxyLlm
    }
}

internal fun shouldTriggerAutoRepair(review: ScoredMeshReview): Boolean =
    review.suggestion.isNotBlank() && (review.score < 82f || review.geometry < 72)

internal fun shouldAcceptRepair(before: ScoredMeshReview, after: ScoredMeshReview): Boolean =
    after.score >= before.score + 5f && after.intent >= before.intent && after.geometry >= before.geometry

internal fun shouldTriggerLayoutPatch(review: LayoutReviewResult): Boolean =
    review.updates.isNotEmpty() && review.score < 80f

internal fun shouldAcceptLayoutPatch(
    beforeScore: Float,
    afterScore: Float,
    beforeWarnings: Int,
    afterWarnings: Int,
): Boolean = afterWarnings <= beforeWarnings && afterScore >= beforeScore + 5f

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

    suspend fun evaluateLayout(
        config: AiSettings,
        sheet: ReviewSheet,
        props: List<Prop>,
        beat: String = "",
    ): LayoutReviewResult = withContext(Dispatchers.Default) {
        val movable = props.filter { it.lamp == null && it.buildRole != BuildRole.SHELL }
        val validIds = movable.mapTo(mutableSetOf(), Prop::id)
        val catalog = movable.joinToString("\n") { prop ->
            val size = propBounds(prop).let { it.max + it.min * -1f }
            String.format(
                Locale.US,
                "#%d %s pos=(%.2f,%.2f,%.2f) yaw=%.0f size=(%.2f,%.2f,%.2f)",
                prop.id, prop.label.take(24),
                prop.position.x, prop.position.y, prop.position.z,
                prop.rotation.y, size.x, size.y, size.z,
            )
        }
        val prompt = buildString {
            append(LAYOUT_INSTRUCTIONS)
            if (beat.isNotBlank()) append("\n场景指令：").append(beat.trim().take(200))
            if (catalog.isNotBlank()) append("\n可微调物件列表：\n").append(catalog)
        }
        val result = requestReview(config, sheet, prompt)
        val rawScore = result.optDouble("score", Double.NaN).toFloat()
        val score = if (rawScore.isFinite()) {
            rawScore.coerceIn(0f, 100f)
        } else if (result.has("spatial") || result.has("composition")) {
            val spatial = finiteOr(result, "spatial", 80f).coerceIn(0f, 100f)
            val comp = finiteOr(result, "composition", 80f).coerceIn(0f, 100f)
            ((spatial + comp) * .5f).coerceIn(0f, 100f)
        } else 80f
        val finding = readText(result, "finding", 220)
        require(finding.isNotEmpty())
        val rawUpdates = result.optJSONArray("updates") ?: JSONArray()
        val updates = buildList {
            for (i in 0 until minOf(rawUpdates.length(), 6)) {
                val item = rawUpdates.optJSONObject(i) ?: continue
                val id = item.optInt("id", Int.MIN_VALUE)
                if (id !in validIds) continue
                val dx = finiteOr(item, "dx", 0f).coerceIn(-1.5f, 1.5f)
                val dy = finiteOr(item, "dy", 0f).coerceIn(-.4f, .4f)
                val dz = finiteOr(item, "dz", 0f).coerceIn(-1.5f, 1.5f)
                val dyaw = finiteOr(item, "dyaw", 0f).coerceIn(-180f, 180f)
                val scale = finiteOr(item, "scale", 1f).coerceIn(.7f, 1.4f)
                if (abs(dx) < .02f && abs(dy) < .02f && abs(dz) < .02f && abs(dyaw) < 3f && abs(scale - 1f) < .03f) {
                    continue
                }
                add(PropUpdate(id, V3(dx, dy, dz), scale, dyaw))
            }
        }
        LayoutReviewResult(score, finding, updates)
    }

    private fun finiteOr(obj: JSONObject, key: String, fallback: Float): Float {
        val value = obj.optDouble(key, Double.NaN).toFloat()
        return if (value.isFinite()) value else fallback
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
        if (config.llmKey.isNotBlank()) body.put("thinking", JSONObject().put("type", "disabled"))
        val llm = if (config.llmKey.isNotBlank()) {
            AiSettings(base = config.llmBase, key = config.llmKey, vision = model)
        } else {
            config.forLlm()
        }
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

        const val LAYOUT_INSTRUCTIONS = """你是电影美术指导。四格依次是 CAMERA（导演机位）、TOP（俯视平面）、3/4-R（右前俯瞰）、3/4-L（左前俯瞰），图中带青色角标 #数字 对应可微调道具或演员。
评估重点：穿模重叠、悬空未落地、间距过挤或过散、朝向背离焦点、机位前景遮挡。不要修改 SHELL 建筑结构，也不要输出代码。
仅返回严格 JSON {"code":"抄写图顶 LAYOUT 后六位数字","score":0..100,"finding":"中文具体布局问题描述，限150字","updates":[{"id":2,"dx":0.0,"dy":0.0,"dz":0.0,"dyaw":0.0,"scale":1.0}]}；若已优秀无须调整，updates 返回空数组 []。"""
    }
}
