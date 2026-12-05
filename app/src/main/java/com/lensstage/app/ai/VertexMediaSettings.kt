package com.lensstage.app.ai

enum class MediaProvider(val videoName: String) {
    ARK("Seedance"), VERTEX("Veo")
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

    private companion object {
        val MODEL_ID = Regex("[a-z][a-z0-9.-]{1,99}")
    }
}
