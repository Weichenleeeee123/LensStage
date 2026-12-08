package com.lensstage.app.ai

import java.net.URI

enum class MediaProvider(val videoName: String) {
    TRIAL("免费体验"), ARK("Seedance"), VERTEX("Veo"), VERTEX_PROXY("Veo")
}

class VertexMediaSettings(
    val project: String = "",
    val region: String = "us-central1",
    val imageModel: String = "gemini-2.5-flash-image",
    val videoModel: String = "veo-3.1-generate-001",
    val accessToken: String = ""
) {
    init {
        require(project.isEmpty() || project.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")))
        require(region.matches(Regex("[a-z]+(?:-[a-z]+)+[0-9]+")))
        require(imageModel.matches(MODEL_ID) && videoModel.matches(MODEL_ID))
        require(accessToken.none(Char::isWhitespace))
    }

    internal fun endpoint(model: String, action: String): String {
        require(project.isNotBlank())
        return "https://$region-aiplatform.googleapis.com/v1/projects/$project/locations/$region" +
            "/publishers/google/models/$model:$action"
    }

    internal fun globalEndpoint(model: String, action: String): String {
        require(project.isNotBlank())
        return "https://aiplatform.googleapis.com/v1/projects/$project/locations/global" +
            "/publishers/google/models/$model:$action"
    }

    private companion object {
        val MODEL_ID = Regex("[a-z][a-z0-9.-]{1,99}")
    }
}

class VertexProxySettings(
    val base: String = "",
    val accessToken: String = "",
) {
    init {
        if (base.isNotEmpty()) {
            val url = runCatching { URI(base) }.getOrNull()
            require(url != null && url.scheme == "https" && !url.host.isNullOrBlank() &&
                url.userInfo == null && url.rawQuery == null && url.rawFragment == null)
        }
        require(accessToken.isEmpty() || accessToken.matches(Regex("[A-Za-z0-9_-]{32,128}")))
    }

    internal fun endpoint(operation: VertexMediaOperation) = base.trimEnd('/') + operation.proxyPath

    companion object {
        internal fun fromDebugEnv(base: String, token: String): VertexProxySettings {
            val endpoint = runCatching { VertexProxySettings(base.trimEnd('/')) }
                .getOrDefault(VertexProxySettings())
            if (endpoint.base.isBlank()) return endpoint
            return runCatching { VertexProxySettings(endpoint.base, token) }.getOrDefault(endpoint)
        }
    }
}

internal enum class VertexMediaOperation(val action: String, val proxyPath: String) {
    IMAGE("generateContent", "/v1/image"),
    START_VIDEO("predictLongRunning", "/v1/video"),
    POLL_VIDEO("fetchPredictOperation", "/v1/video/status"),
    TRANSCRIBE("generateContent", "/v1/transcribe"),
}
