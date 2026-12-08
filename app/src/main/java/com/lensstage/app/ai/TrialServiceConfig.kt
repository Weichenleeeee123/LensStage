package com.lensstage.app.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.util.UUID

internal const val DEFAULT_TRIAL_BASE = "https://lensstage-vertex-proxy-456258589684.us-central1.run.app"
internal const val TRIAL_CLIENT_HEADER = "X-LensStage-Client-Id"
private const val TRIAL_PREFS = "trial_identity"

data class TrialQuota(
    val enabled: Boolean,
    val voiceLimit: Int,
    val voiceRemaining: Int,
    val llmLimit: Int,
    val llmRemaining: Int,
    val imageLimit: Int,
    val imageRemaining: Int,
    val videoLimit: Int = 0,
    val videoRemaining: Int = 0,
    val resetUtc: String = "",
)

internal object TrialClientIdentity {
    @Synchronized
    fun getOrCreate(ctx: Context): String {
        val prefs = ctx.applicationContext.getSharedPreferences(TRIAL_PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString("client_id", null)?.trim().orEmpty()
        if (existing.matches(Regex("[A-Za-z0-9_-]{8,64}"))) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("client_id", created).apply()
        return created
    }
}

internal class TrialQuotaClient(
    private val fetcher: suspend (URL, Map<String, String>) -> ByteArray = { url, headers ->
        AiHttp.request(url, null, null, null, readTimeout = 8_000, extraHeaders = headers)
    },
) {
    suspend fun fetch(base: String, clientId: String): TrialQuota? = withContext(Dispatchers.IO) {
        val cleanBase = base.trimEnd('/')
        if (cleanBase.isBlank()) return@withContext null
        runCatching {
            val headers = if (clientId.isNotBlank()) mapOf(TRIAL_CLIENT_HEADER to clientId) else emptyMap()
            val bytes = fetcher(URL("$cleanBase/v1/trial/quota"), headers)
            parse(JSONObject(bytes.toString(Charsets.UTF_8)))
        }.getOrNull()
    }

    companion object {
        internal fun parse(root: JSONObject): TrialQuota {
            val limits = root.optJSONObject("limits") ?: JSONObject()
            val remaining = root.optJSONObject("remaining") ?: JSONObject()
            return TrialQuota(
                enabled = root.optBoolean("enabled", false),
                voiceLimit = limits.optInt("voice", 0),
                voiceRemaining = remaining.optInt("voice", 0),
                llmLimit = limits.optInt("llm", 0),
                llmRemaining = remaining.optInt("llm", 0),
                imageLimit = limits.optInt("image", 0),
                imageRemaining = remaining.optInt("image", 0),
                videoLimit = limits.optInt("video", 0),
                videoRemaining = remaining.optInt("video", 0),
                resetUtc = root.optString("reset_utc", ""),
            )
        }
    }
}
