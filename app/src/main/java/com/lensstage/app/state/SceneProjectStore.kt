package com.lensstage.app.state

import com.lensstage.app.domain.*
import com.lensstage.app.render.ProceduralBlueprint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

data class SceneProjectInfo(val projectId: String, val name: String, val updatedAtMs: Long)

internal class SceneProjectStore(filesDir: File) {
    private val directory = File(filesDir, "projects")

    fun list(): List<SceneProjectInfo> = directory.listFiles { file -> file.extension == "json" }.orEmpty()
        .mapNotNull { file ->
            runCatching {
                val doc = JSONObject(file.readText())
                doc.takeUnless { it.optBoolean("trashed") || it.optBoolean("draft") }
                    ?.let(::info)?.takeIf { it.projectId == file.nameWithoutExtension }
            }.getOrNull()
        }.sortedByDescending(SceneProjectInfo::updatedAtMs)

    fun save(state: SetState, name: String): SceneProjectInfo {
        val id = state.currentProjectId ?: UUID.randomUUID().toString()
        val summary = SceneProjectInfo(id, name.trim().ifBlank { "未命名场次" }, System.currentTimeMillis())
        write(id, encodeScene(state).put("projectId", id).put("name", summary.name).put("updatedAtMs", summary.updatedAtMs))
        return summary
    }

    fun saveDraft(state: SetState) = write("draft", encodeScene(state)
        .put("draft", true).put("currentProjectId", state.currentProjectId).put("draftBoardId", state.draftBoardId)
        .put("updatedAtMs", System.currentTimeMillis()))

    fun loadDraft(newerThanMs: Long = Long.MIN_VALUE): SetState? = runCatching {
        val doc = JSONObject(projectFile("draft").readText())
        if (!doc.optBoolean("draft") || doc.optBoolean("cleared") || doc.getLong("updatedAtMs") <= newerThanMs) null
        else decodeScene(doc, doc.textOrNull("currentProjectId"))
    }.getOrNull()

    fun clearDraft() {
        if (projectFile("draft").isFile) write("draft", JSONObject().put("draft", true).put("cleared", true))
    }

    private fun encodeScene(state: SetState) = JSONObject()
            .put("style", state.style.name).put("script", state.script).put("customStylePrompt", state.customStylePrompt)
            .put("castImagePath", state.castImagePath).put("anchorShotId", state.anchorShotId)
            .put("anchorManuallyCleared", state.anchorManuallyCleared)
            .put("builtInCastStyle", state.builtInCastStyle?.name)
            .put("camera", (state.activeMotionPlayback?.returnCamera ?: state.camera).let { camera ->
                JSONObject().put("position", vector(camera.position)).put("yaw", camera.yaw)
                    .put("pitch", camera.pitch).put("roll", camera.roll)
            })
            .put("focal", state.activeMotionPlayback?.returnFocal ?: state.focal)
            .put("aspectScope", state.activeMotionPlayback?.returnAspectScope ?: state.aspectScope).put("fullSet", state.fullSet)
            .put("selected", state.selected).put("props", JSONArray(state.props.map(::encodeProp)))
    fun load(id: String): SetState? {
        val file = projectFile(id)
        if (!file.isFile) return null
        val doc = JSONObject(file.readText())
        if (doc.optBoolean("trashed") || doc.optBoolean("draft")) return null
        require(info(doc).projectId == id)
        return decodeScene(doc, id)
    }

    private fun decodeScene(doc: JSONObject, id: String?): SetState {
        val camera = doc.getJSONObject("camera")
        val props = doc.getJSONArray("props")
        return SetState(
            currentProjectId = id, style = Style.valueOf(doc.getString("style")), script = doc.getString("script"),
            customStylePrompt = doc.optString("customStylePrompt"), castImagePath = doc.textOrNull("castImagePath"),
            anchorShotId = doc.textOrNull("anchorShotId"),
            anchorManuallyCleared = doc.optBoolean("anchorManuallyCleared"),
            draftBoardId = doc.textOrNull("draftBoardId").takeIf { doc.optBoolean("draft") },
            builtInCastStyle = doc.textOrNull("builtInCastStyle")?.let(Style::valueOf),
            camera = Camera(camera.getJSONArray("position").vector(), camera.float("yaw"), camera.float("pitch"),
                camera.optDouble("roll", 0.0).toFloat()),
            focal = doc.getInt("focal"), aspectScope = doc.getBoolean("aspectScope"), fullSet = doc.getBoolean("fullSet"),
            selected = doc.optInt("selected", -1), props = List(props.length()) { decodeProp(props.getJSONObject(it)) },
        )
    }

    fun trash(id: String) {
        val doc = JSONObject(projectFile(id).readText())
        write(id, doc.put("trashed", true))
    }

    private fun projectFile(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,80}")))
        return File(directory, "$id.json")
    }

    private fun write(id: String, doc: JSONObject) {
        val destination = projectFile(id)
        check(directory.isDirectory || directory.mkdirs())
        val pending = File(directory, "$id.pending")
        pending.writeText(doc.toString())
        Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun info(doc: JSONObject) = SceneProjectInfo(doc.getString("projectId"), doc.getString("name"), doc.getLong("updatedAtMs"))

    private fun encodeProp(prop: Prop): JSONObject {
        val model = when (val value = prop.model) {
            is Model.Stock -> JSONObject().put("type", "stock").put("asset", value.asset.name)
            is Model.Blueprint -> JSONObject().put("type", "blueprint").put("blueprint", ProceduralBlueprint.encode(value))
            is Model.CodeMesh -> JSONObject().put("type", "code").put("title", value.title).put("code", value.code)
        }
        val lamp = prop.lamp?.let {
            JSONObject().put("gel", it.gel.name).put("intensity", it.intensity).put("temperature", it.temperature)
                .put("beam", it.beam.name)
        }
        return JSONObject().put("id", prop.id).put("model", model).put("position", vector(prop.position))
            .put("rotation", vector(prop.rotation)).put("scale", prop.scale).put("lamp", lamp).put("buildRole", prop.buildRole.name)
            .put("actorName", prop.actorName).put("actorAppearance", prop.actorAppearance)
            .put("direction", prop.direction?.let { tag ->
                JSONObject().put("key", tag.key).put("beat", tag.beat).put("links", JSONArray(tag.links.map { link ->
                    JSONObject().put("kind", link.kind).put("target", link.target).put("via", link.via)
                }))
            })
    }

    private fun decodeDirection(doc: JSONObject): DirectionTag? {
        fun JSONObject.text(field: String) = (opt(field) as? String)?.takeIf { it.isNotBlank() }
        val key = doc.text("key") ?: return null
        val links = doc.optJSONArray("links") ?: JSONArray()
        return DirectionTag(key, doc.text("beat").orEmpty(), (0 until links.length()).mapNotNull { i ->
            val link = links.optJSONObject(i) ?: return@mapNotNull null
            val kind = link.text("kind") ?: return@mapNotNull null
            val target = link.text("target") ?: return@mapNotNull null
            val via = if (link.isNull("via")) null else link.text("via") ?: return@mapNotNull null
            DirectionLink(kind, target, via)
        })
    }

    private fun decodeProp(doc: JSONObject): Prop {
        val model = doc.getJSONObject("model")
        val value = when (model.getString("type")) {
            "stock" -> Model.Stock(Asset.valueOf(model.getString("asset")))
            "blueprint" -> ProceduralBlueprint.decode(model.getJSONObject("blueprint").toString())
            "code" -> CodeCadEngine.compileToModel(model.getString("title"), model.getString("code")).first
            else -> error("Unknown scene model")
        }
        val lamp = doc.optJSONObject("lamp")?.let {
            Lamp(Gel.valueOf(it.getString("gel")), it.float("intensity"),
                if (it.isNull("temperature")) null else it.getInt("temperature"),
                it.textOrNull("beam")?.let(LampBeam::valueOf) ?: LampBeam.STANDARD)
        }
        return Prop(doc.getInt("id"), value, doc.getJSONArray("position").vector(), doc.getJSONArray("rotation").vector(),
            doc.float("scale"), lamp, BuildRole.valueOf(doc.getString("buildRole")), actorName = doc.textOrNull("actorName"),
            direction = doc.optJSONObject("direction")?.let(::decodeDirection),
            actorAppearance = doc.textOrNull("actorAppearance"))
    }

    private fun vector(value: V3) = JSONArray(listOf(value.x, value.y, value.z))
    private fun JSONArray.vector() = V3(getDouble(0).toFloat(), getDouble(1).toFloat(), getDouble(2).toFloat())
    private fun JSONObject.float(key: String) = getDouble(key).toFloat()
    private fun JSONObject.textOrNull(key: String) = if (isNull(key)) null else getString(key)
}
