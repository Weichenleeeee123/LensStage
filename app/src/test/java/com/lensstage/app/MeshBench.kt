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
        // The JSON-lines bridge is a single request/reply stream even when mesh jobs run concurrently.
        override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject = synchronized(this) {
            check(route == "chat/completions")
            val repair = body.getJSONArray("messages").length() > 2
            send(JSONObject().put("stage", stage).put("body", body).put("repair", repair))
            val reply = read()
            if (reply.has("error")) error(reply.getString("error"))
            reply
        }
        override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected GET")
        override suspend fun download(url: String): ByteArray = error("Unexpected download")
        override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
            error("Unexpected image generation")
    }

    private fun V3.json() = JSONArray(listOf(x,y,z))
    private fun geometry(scene: BlueprintResult, prompt: String, preview: JSONArray): JSONObject {
        val props = scene.props
        val hero = sceneHero(props)
        val setup = requireNotNull(scene.camera) { "缺少机位" }
        val c = setup.camera
        val result = JSONObject().put("prompt", prompt).put("source", scene.source)
            .put("checks", JSONArray().apply {
                scene.draft?.let { draft ->
                    put(JSONObject().put("name","全部模型已完成").put("ok",false)
                        .put("detail",draft.failures.keys.joinToString()))
                }
            })
            .put("camera", JSONObject().put("position", c.position.json()).put("yaw", c.yaw)
                .put("pitch", c.pitch).put("roll", c.roll).put("focal", setup.focal))
            .put("actors", props.count { it.actorAsset != null })
            .put("heroId", hero?.id ?: JSONObject.NULL)
            .put("heroCode", (hero?.model as? Model.CodeMesh)?.code.orEmpty())
            .put("heroSize", hero?.let { propBounds(it).let { b -> (b.max + b.min * -1f).json() } })
            .put("preview",preview).put("warnings",JSONArray(scene.warnings))
            .put("inBounds", props.filter { it.lamp == null }.all(::insideStageDeck))
        val links = directionContext(props).getJSONArray("relations")
        val relations = JSONArray()
        val intents = List(links.length()) { index ->
            val item = links.getJSONObject(index)
            BlockingIntent(item.getString("kind"),item.getInt("subject"),item.getInt("target"),
                item.optInt("via",-1).takeIf { it >= 0 })
        }
        val checks = inspectRelations(props,intents,setup,propBounds(hero ?: props.first()).center)
        for ((index, intent) in intents.withIndex()) {
            val (kind,a,b,via) = intent
            val issues = checks[index]
            relations.put(JSONObject().put("from",a).put("to",b).put("type",kind)
                .put("via",via).put("ok",issues.isEmpty()).put("detail",issues.joinToString("，")))
        }
        result.put("relations",relations)
        val objects = JSONArray()
        for (p in props) {
            val bounds = propBounds(p)
            val kind = when {
                p.lamp != null -> "light"
                p.actorAsset != null -> "actor"
                p.buildRole == BuildRole.SHELL -> "shell"
                p.model is Model.CodeMesh -> "mesh"
                else -> "stock"
            }
            objects.put(JSONObject().put("id",p.id).put("name",p.label).put("kind",kind)
                .put("editable",kind == "mesh").put("code",(p.model as? Model.CodeMesh)?.code)
                .put("asset",(p.model as? Model.Stock)?.asset?.name)
                .put("position",p.position.json()).put("rotation",p.rotation.json()).put("scale",p.scale)
                .put("min",bounds.min.json()).put("max",bounds.max.json()))
        }
        result.put("objects",objects)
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
                    parts.put(JSONObject().put("id",p.id).put("role", p.buildRole.name).put("color", tint.json())
                        .put("positions", vertices).put("indices", JSONArray(part.indices)))
                }
                is Model.Stock -> stocks.put(JSONObject().put("id",p.id).put("asset", model.asset.name.lowercase())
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
            val start = System.nanoTime()
            val frames = JSONArray()
            var scene = SceneBlueprintClient(io).buildProgressive(config, prompt, null, Style.SUN,false,{ phase ->
                if (phase == ScenePhase.HERO) io.stage = "mesh"
            },{ snapshot ->
                val phase = when {
                    frames.length() == 0 -> "layout"
                    snapshot.growingIds.isEmpty() -> "final"
                    else -> "mesh"
                }
                frames.put(JSONObject().put("phase",phase).put("label",snapshot.label)
                    .put("ms",(System.nanoTime()-start)/1_000_000).put("count",snapshot.props.size))
            })
            check(scene.fallbackReason == null && !scene.source.contains("离线")) { "发生预设降级" }
            send(JSONObject().put("geometry", geometry(scene, prompt,frames)))
            while (true) {
                val command = read()
                if (!command.has("edit")) break
                val hero = if (command.has("targetId")) {
                    requireNotNull(scene.props.singleOrNull { it.id == command.getInt("targetId") &&
                        it.model is Model.CodeMesh && it.buildRole != BuildRole.SHELL }) { "无法确认指定改模对象" }
                } else requireNotNull(sceneHero(scene.props))
                val mesh = hero.model as Model.CodeMesh
                io.stage = "edit"
                val revision = CodeCadClient(io).refine(config, mesh.title, mesh.code, command.getString("edit"))
                check(revision.model != mesh) { "改模未生效，保留原模型" }
                val candidate = scene.copy(props = scene.props.map {
                    if (it.id == hero.id) it.copy(model = revision.model) else it
                }, source = revision.source)
                checkLocalPlacement(scene.props, candidate.props)
                send(JSONObject().put("geometry", geometry(candidate, command.optString("prompt", prompt),frames)))
                scene = candidate
            }
        } catch (e: Exception) {
            send(JSONObject().put("error", e.message?.take(400) ?: e.javaClass.simpleName))
        }
    }
}
