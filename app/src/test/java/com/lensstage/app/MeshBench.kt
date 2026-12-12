package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import com.lensstage.app.state.checkLocalPlacement
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** JSON lines bridge for tools/mesh_bench.py. Only the Python process has the API credential. */
object MeshBench {
    private val input = System.`in`.bufferedReader(Charsets.UTF_8)
    private fun read() = JSONObject(checkNotNull(input.readLine()))
    private fun send(message: JSONObject) {
        System.out.write((message.toString() + "\n").toByteArray(Charsets.UTF_8))
        System.out.flush()
    }

    private class Transport : AiTransport {
        var stage = "plan"
        override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
            check(route == "chat/completions")
            val repair = body.getJSONArray("messages").length() > 2
            send(JSONObject().put("stage", stage).put("body", body).put("repair", repair))
            val reply = read()
            if (reply.has("error")) error(reply.getString("error"))
            return reply
        }
        override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected GET")
        override suspend fun download(url: String): ByteArray = error("Unexpected download")
        override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
            error("Unexpected image generation")
    }

    private fun V3.json() = JSONArray(listOf(x,y,z))
    private fun geometry(scene: BlueprintResult, prompt: String): JSONObject {
        val props = scene.props
        val hero = requireNotNull(sceneHero(props)) { "没有可编辑的自定义网格" }
        val setup = requireNotNull(scene.camera) { "缺少机位" }
        val c = setup.camera
        val result = JSONObject().put("prompt", prompt).put("source", scene.source)
            .put("camera", JSONObject().put("position", c.position.json()).put("yaw", c.yaw)
                .put("pitch", c.pitch).put("roll", c.roll).put("focal", setup.focal))
            .put("actors", props.count { it.actorAsset != null })
            .put("heroCode", (hero.model as Model.CodeMesh).code)
            .put("heroSize", propBounds(hero).let { (it.max + it.min * -1f).json() })
            .put("inBounds", props.filter { it.lamp == null }.all(::insideStageDeck))
        val parts = JSONArray()
        val stocks = JSONArray()
        for (p in props.filter { it.lamp == null }) {
            val transform = Mat4.translate(p.position.x, p.position.y, p.position.z) *
                Mat4.rotateEulerDeg(p.rotation.x, p.rotation.y, p.rotation.z) * Mat4.scale(p.scale,p.scale,p.scale)
            when (val model = p.model) {
                is Model.CodeMesh -> for (part in model.parts) {
                    val pos = part.positions
                    val vertices = JSONArray()
                    for (i in pos.indices step 3) {
                        val x = pos[i]; val y = pos[i+1]; val z = pos[i+2]
                        vertices.put(transform.transformX(x,y,z)).put(transform.transformY(x,y,z)).put(transform.transformZ(x,y,z))
                    }
                    val tint = part.color ?: V3(part.shade, part.shade, part.shade)
                    parts.put(JSONObject().put("role", p.buildRole.name).put("color", tint.json())
                        .put("positions", vertices).put("indices", JSONArray(part.indices)))
                }
                is Model.Stock -> stocks.put(JSONObject().put("asset", model.asset.name.lowercase())
                    .put("matrix", JSONArray(transform.m)))
                is Model.Blueprint -> error("未支持旧 Blueprint 网格，不能静默忽略")
            }
        }
        return result.put("parts", parts).put("stocks", stocks)
    }

    @JvmStatic fun main(args: Array<String>) = runBlocking {
        val request = read()
        val io = Transport()
        val config = AiSettings(llmKey = "fixture")
        val prompt = request.getString("prompt")
        try {
            var scene = SceneBlueprintClient(io).build(config, prompt, null, Style.SUN) { phase ->
                if (phase == ScenePhase.HERO) io.stage = "mesh"
            }
            check(scene.fallbackReason == null && !scene.source.contains("离线")) { "发生预设降级" }
            send(JSONObject().put("geometry", geometry(scene, prompt)))
            while (true) {
                val command = read()
                if (!command.has("edit")) break
                val hero = requireNotNull(sceneHero(scene.props))
                val mesh = hero.model as Model.CodeMesh
                io.stage = "edit"
                val revision = CodeCadClient(io).refine(config, mesh.title, mesh.code, command.getString("edit"))
                check(revision.model != mesh) { "改模未生效，保留原模型" }
                val candidate = scene.copy(props = scene.props.map {
                    if (it.id == hero.id) it.copy(model = revision.model) else it
                }, source = revision.source)
                checkLocalPlacement(scene.props, candidate.props)
                send(JSONObject().put("geometry", geometry(candidate, command.optString("prompt", prompt))))
                scene = candidate
            }
        } catch (e: Exception) {
            send(JSONObject().put("error", e.message?.take(400) ?: e.javaClass.simpleName))
        }
    }
}
