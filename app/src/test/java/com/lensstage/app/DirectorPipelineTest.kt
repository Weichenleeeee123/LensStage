package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DirectorPipelineTest {
    @Test fun behindUsesActorGazeAndPreservesSpeakerIdentity() {
        val plan = JSONObject("""{"nodes":[
            {"id":"a","kind":"actor","at":[1,0,0]},
            {"id":"b","kind":"actor","at":[-1,0,0]},
            {"id":"sign","kind":"panel","at":[-3,0,0],"yaw":90}],
            "relations":[{"kind":"facing","subject":"a","target":"b"},
            {"kind":"facing","subject":"b","target":"a"},
            {"kind":"behind","subject":"sign","target":"a"}]}""")
        val graph = decodeDirectorGraph(plan,Style.SUN)
        val layout = DirectorLayout(graph)
        val placed = layout.arrangeActors(layout.snapshots())
        val solved = solveBlocking(placed,graph.relations,graph.camera,V3(y=1f))
        assertEquals("a",solved.props.first().direction?.key)
        assertTrue(solved.props.first().position.x < 0)
        assertFalse(solved.warnings.any { "背后" in it })
        val turned = solved.props.map { if (it.id == 0) it.copy(rotation=V3(y=-90f)) else it }
        assertTrue(inspectBlocking(turned,graph.relations,solved.camera,V3(y=1f)).any { "背后" in it })
    }

    @Test fun partialBuildRemapsRelationsAndRetriesOnlyFailedSources(): Unit = runBlocking {
        val plan = """{"focus":"bad","nodes":[
            {"id":"bad","kind":"mesh","brief":"base","at":[-3,0,0],"size":[1,1,1]},
            {"id":"copy","copyOf":"bad","at":[3,0,0]},
            {"id":"child","kind":"block","on":"bad","at":[-3,0,0],"size":[0.2,0.1,0.2]},
            {"id":"actor","kind":"actor","at":[0,0,2]},
            {"id":"good","kind":"mesh","brief":"post","at":[0,0,-1]}
        ],"relations":[{"kind":"visible","subject":"actor","target":"bad"},
            {"kind":"facing","subject":"actor","target":"good"}]}"""
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        var retry = false
        val client = SceneBlueprintClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject {
                val message = body.getJSONArray("messages").getJSONObject(1).getString("content")
                if (retry) assertTrue(message.contains("上次校验未通过"))
                val request = message.substringBefore('\n')
                if (request != "build") assertTrue(body.getJSONArray("messages").getJSONObject(0)
                    .getString("content").startsWith(CodeCadClient.SCENE_PROP_PROMPT))
                calls += request
                val answer = when (request) {
                    "build" -> plan
                    "base" -> if (retry) "box(1,1,1)" else "box(1,)"
                    "post" -> "box(.3,1,.3)"
                    else -> error("Unexpected request")
                }
                return JSONObject().put("choices",JSONArray().put(JSONObject().put("message",
                    JSONObject().put("content",answer))))
            }
        })
        val config = AiSettings(key="fixture")
        val partial = client.buildProgressive(config,"build",null,Style.SUN,false,{},{})
        assertTrue(partial.source.contains("部分完成"))
        assertEquals(listOf("actor","good"),partial.props.mapNotNull { it.direction?.key })
        assertEquals(listOf(BlockingIntent("facing",0,1)),directionIntents(partial.props))
        assertEquals(partial.props.size,partial.props.map { it.id }.toSet().size)
        assertEquals(3,partial.warnings.count { it.startsWith("待补") })
        val draft = checkNotNull(partial.draft)
        val cached = draft.completed.getValue("good")
        val before = calls.size
        retry = true
        val restored = client.retryMissing(config,draft)
        assertEquals(listOf("base"),calls.drop(before))
        assertNull(restored.draft)
        assertSame(cached,restored.props[4].model)
        assertEquals(5, restored.props.count { it.direction != null })
        assertEquals(2,directionIntents(restored.props).size)
    }

    @Test fun removingAContactOnRetryCannotHideADisconnectedAssembly(): Unit = runBlocking {
        val bad = """part("rail") { box(1,.1,.1) }
            part("leg") { translate(2,0,0) { box(.1,1,.1) } } join("rail","leg")"""
        val fixed = bad.replace("translate(2","translate(.4")
        val replies = Replies(bad, "box(.1,1,.1)", fixed)
        val result = CodeCadClient(replies).generate(AiSettings(key="fixture"),"栏杆",requireGenerated=true)
        assertEquals(3,replies.calls)
        assertEquals(setOf(setOf("rail","leg")), result.report.joints)
    }

    @Test fun droppingMissingSceneryOnRetryCannotPassTheInventory() {
        val initial = JSONObject("""{"requirements":[{"text":"远处的山峰","ids":["peak"]}]}""")
        val revised = JSONObject("""{"nodes":[{"id":"path","kind":"block"}]}""")
        assertThrows(CustomMeshUnavailable::class.java) {
            checkRetainedRequirements(initial, revised, decodeDirectorGraph(revised, Style.SUN))
        }
    }

    @Test fun contactsAreCheckedAfterTransformsAndAcrossEmptySpace() {
        fun compile(shift: Double) = CodeCadEngine.compileGeneratedToModel("转盘", """
            part("outer") { translate(0,.05,0) { ring(.5,.05,axis="y") } }
            translate($shift,0,0) { part("post") { grounded { cylinder(.025,.4) } } }
            join("post","outer")
        """.trimIndent())
        // Both sit on the floor, and the ring's bounding box contains the post.
        assertThrows(CodeCadException::class.java) { compile(0.0) }
        val (model, report) = compile(.45)
        assertEquals(setOf(setOf("outer","post")),report.joints)
        assertEquals(model.parts,CodeCadEngine.compileToModel("重开",model.code).first.parts)
        assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compile("part(\"base\") { box(1,1,1) } join(\"base\",\"missing\")")
        }
    }

    @Test fun planningAndGeometryRepairStayInTheirOwnStages(): Unit = runBlocking {
        val plan = """{"requirements":[{"text":"路标","ids":["sign"]},{"text":"长椅","ids":["bench"]}],
            "nodes":[{"id":"sign","kind":"mesh","joints":[["pole","plate"]]},
                     {"id":"bench","kind":"block","at":[2,0,0]}]}"""
        val incomplete = JSONObject(plan).apply { getJSONArray("nodes").remove(1) }
        val valid = """part("pole") { grounded { box(.1,1,.1) } }
            part("plate") { translate(0,1.1,0) { box(.7,.24,.08) } }
            join("plate","pole")"""
        val replies = Replies(incomplete.toString(),plan,"box(1,1,1)",valid)
        val result = SceneBlueprintClient(replies).buildProgressive(AiSettings(key="fixture"),
            "路标旁边有长椅",null,Style.SUN,false,{},{})
        assertEquals(4,replies.calls)
        assertEquals(valid,(result.props.first().model as Model.CodeMesh).code)
        assertThrows(CustomMeshUnavailable::class.java) {
            decodeDirectorGraph(JSONObject(plan.replace("[\"bench\"]","[\"bench\",\"bench\"]")),Style.SUN)
        }
    }

    @Test fun coverRequiresHeadroomAndARealSurfaceEvenAfterMovingTheActor(): Unit = runBlocking {
        val plan = """{"nodes":[{"id":"bridge","kind":"mesh","size":[4,2.5,2]},
            {"id":"p","kind":"actor","pose":"STANDOFF","at":[4,0,0],"under":"bridge"},
            {"id":"q","kind":"actor","pose":"STANDOFF","at":[-4,0,0],"under":"bridge"}]}"""
        val bridge = """mirror("x") { translate(1.8,1.2,0) { box(.2,2.4,2) } }
            translate(0,2.4,0) { box(4,.2,2) }"""
        val replies = Replies(plan,"box(4,2.5,2)",bridge)
        val result = SceneBlueprintClient(replies).buildProgressive(AiSettings(key="fixture"),
            "两人站在桥下",null,Style.SUN,false,{},{})
        assertEquals(3,replies.calls)
        val cover = SightProp(result.props.first())
        for (p in result.props.slice(1..2)) assertTrue(cover.covers(propBounds(p)))
        val intents = directionIntents(result.props)
        assertEquals(2,intents.count { it.kind == "under" })
        val moved = result.props.map { if (it.id == 1) it.copy(position = V3(x=4f)) else it }
        assertTrue(inspectBlocking(moved,intents,result.camera!!,V3()).any { "下方" in it })
        val frame = CodeCadEngine.compileToModel("天窗",
            """mirror("x") { translate(1,1.2,0) { box(.3,2.4,2) } }""").first
        assertFalse(SightProp(Prop(0,frame,V3())).covers(propBounds(stock(1,Asset.STANDOFF,V3()))))
    }

    @Test fun duplicateSeatIsReplannedBeforeBuildingAndRisksStaySeparateFromChecks(): Unit = runBlocking {
        val duplicate = cafe.replace("\"kind\":\"mesh\",\"brief\":\"磨砂台灯\",\"at\":[-3,0,0]",
            "\"kind\":\"mesh\",\"name\":\"额外座椅\",\"at\":[-1,0,2]")
        val corrected = JSONObject(cafe).put("risks",JSONArray().put("注意门口逆光").put("")).toString()
        val replies = Replies(duplicate,corrected,"box(.3,.6,.3)")
        val frames = mutableListOf<DirectorPreview>()
        val result = SceneBlueprintClient(replies).buildProgressive(AiSettings(key="fixture"),
            "他坐在店里等人",null,Style.SUN,false,{}, { frames += it })
        assertEquals(3,replies.calls)
        assertEquals(listOf("注意门口逆光"),frames.first().risks)
        assertFalse("注意门口逆光" in result.warnings)
    }

    @Test fun truncatedButParsableReplyNeedsFreshCompleteCode(): Unit = runBlocking {
        var calls = 0
        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject {
                calls++
                if (calls == 2) assertTrue(body.getJSONArray("messages").toString().contains("截断"))
                val code = if (calls == 1) "box(1,1,1)" else "box(2,1,1)"
                return JSONObject().put("choices",JSONArray().put(JSONObject()
                    .put("finish_reason",if (calls == 1) "length" else "stop")
                    .put("message",JSONObject().put("content",code))))
            }
        }
        val result = CodeCadClient(transport).generate(AiSettings(key="fixture"),"长方箱",requireGenerated=true)
        assertEquals(2,calls)
        assertEquals(1f,result.report.emissionBounds.single().max.x,.001f)
    }

    @Test fun identicalThinCopiesSurviveMinimumDisplaySizeButDifferentShapesFail() {
        val pair = """{"nodes":[{"id":"a","kind":"mesh","size":[0.02,0.01,0.24]},
            {"id":"b","copyOf":"a","size":[0.02,0.01,0.24]}]}"""
        val nodes = decodeDirectorGraph(JSONObject(pair),Style.SUN).nodes
        assertEquals(nodes.first().size,nodes.last().size)
        assertThrows(CustomMeshUnavailable::class.java) {
            decodeDirectorGraph(JSONObject(pair.replace("0.24]}]","1.24]}]")),Style.SUN)
        }
    }

    private val cafe = """{"beat":"他等在门口对面的桌边","room":[9,3.5,8],"focus":"guest",
        "nodes":[
            {"id":"guest","kind":"actor","pose":"SEATED","at":[-1,0,2]},
            {"id":"door","kind":"door","wall":"back","at":[1,0,-3]},
            {"id":"table","kind":"table","at":[-0.6,0,1],"size":[1,0.73,0.6]},
            {"id":"cup","kind":"column","on":"table","at":[-0.6,0,1],"size":[0.1,0.12,0.1]},
            {"id":"low","kind":"mesh","brief":"磨砂台灯","at":[-3,0,0]},
            {"id":"high","copyOf":"low","at":[3,0,0]}],
        "relations":[{"kind":"visible","subject":"guest","target":"door"},
            {"kind":"facing","subject":"guest","target":"door"},
            {"kind":"frame","subject":"guest","target":"door"}]}"""
    private class Replies(vararg val replies: String): AiTransport by ArkTransport {
        var calls = 0
        override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject {
            assertTrue("Unexpected network call", calls < replies.size)
            return JSONObject().put("choices",JSONArray().put(JSONObject().put("message",
                JSONObject().put("content", replies[calls++]))))
        }
    }
    @Test fun builtInScenerySurvivesFailureOfTheOnlyCustomShape(): Unit = runBlocking {
        val client = SceneBlueprintClient(Replies(cafe,"box(1,)","box(1,)"))
        val partial = client.buildProgressive(AiSettings(key="fixture"),"布景",null,Style.SUN,false,{},{})
        assertEquals(setOf("low"),partial.draft?.failures?.keys)
        assertTrue(partial.props.any { it.direction?.key == "table" })
        assertFalse(partial.props.any { it.direction?.key in setOf("low","high") })
    }

    @Test fun stagingKeepsIndependentIdsAndBuildsOneCopySource(): Unit = runBlocking {
        val replies = Replies(cafe,"stack { cylinder(.35,.15); cylinder(.06,1.5); sphere(.26,16) }")
        val frames = mutableListOf<DirectorPreview>()
        val result = SceneBlueprintClient(replies).buildProgressive(AiSettings(key="fixture"),
            "他坐在店里，抬头就能看到门",null,Style.SUN,false,{}, { frames += it })
        assertEquals(2,replies.calls)
        assertEquals(3,frames.size)
        assertEquals(setOf(4,5),frames[1].growingIds)
        assertEquals(result.props,frames.last().props)
        assertEquals(3,result.props.count { it.buildRole == BuildRole.SHELL })
        assertEquals(1,result.props.count { it.actorAsset != null })
        assertEquals(.73f,propBounds(result.props[3]).min.y,.002f)
        assertEquals(1f,propBounds(result.props[1]).center.x,.01f)
        val guest = result.props[0]
        val toDoor = propBounds(result.props[1]).center + guest.position * -1f
        val expectedHead = Math.toDegrees(kotlin.math.atan2(toDoor.x,toDoor.z).toDouble()).toFloat()
        assertEquals(0f,SliderMath.normalizeYaw(guest.rotation.y - 18f - expectedHead),3f)
        assertTrue(result.props[4].position.x < 0 && result.props[5].position.x > 0)
        assertNotEquals(frames[0].props[4].model,frames[1].props[4].model)
        assertEquals(3,directionContext(result.props).getJSONArray("relations").length())
        assertTrue(result.warnings.toString(),result.warnings.none { "视线" in it })
    }

    @Test fun cancellationDoesNotRequestMoreModelsOrEmitFinal(): Unit = runBlocking {
        val replies = Replies(cafe)
        val error = runCatching {
            SceneBlueprintClient(replies).buildProgressive(AiSettings(key="fixture"),
                "等人",null,Style.SUN,false,{}, { throw CancellationException("stop") })
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(1,replies.calls)
    }

    @Test fun dependencyCycleFailsEarlyAndFreeGeometryKeepsItsOwnSize() {
        val bad = cafe.replace("\"id\":\"table\"","\"id\":\"table\",\"on\":\"cup\"")
        assertThrows(CustomMeshUnavailable::class.java) {
            DirectorLayout(decodeDirectorGraph(JSONObject(bad), Style.SUN)).snapshots()
        }
        val plan = """{"nodes":[{"id":"machine","kind":"mesh","size":[1,1,1],"at":[0,0,0]}]}"""
        val layout = DirectorLayout(decodeDirectorGraph(JSONObject(plan),Style.SUN))
        layout.install(0,CodeCadEngine.compileToModel("车间","box(9,3.5,7)").first)
        val bounds = propBounds(layout.snapshots().single())
        assertEquals(9f,bounds.max.x-bounds.min.x,.001f)
        assertEquals(7f,bounds.max.z-bounds.min.z,.001f)
    }

    @Test fun deepSeekPlannerAndPatchDisableThinkingAndAssembleMultipleCustomMeshes(): Unit = runBlocking {
        val twoMeshPlan = """{"beat":"多件布景","style":"SUN",
            "nodes":[
                {"id":"a","name":"台灯","kind":"mesh","at":[-1.5,0,0],"size":[0.5,0.8,0.5],"brief":"台灯"},
                {"id":"b","name":"茶几","kind":"mesh","at":[1.5,0,0],"size":[1.0,0.6,0.8],"brief":"茶几"}
            ],"focus":"a"}"""
        val bodies = mutableListOf<JSONObject>()
        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                bodies += body
                val sys = body.getJSONArray("messages").getJSONObject(0).getString("content")
                val reply = when {
                    sys.contains("空间导演") -> twoMeshPlan
                    sys.contains("微调导演") -> """{"action":"patch","summary":"调亮"}"""
                    sys.contains("台灯") -> "box(0.4,0.6,0.4)"
                    else -> "box(0.9,0.5,0.7)"
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", reply))
                ))
            }
        }
        val dsSettings = AiSettings(llmKey = "sk-ds-test", vision = "deepseek-flash")
        val frames = mutableListOf<DirectorPreview>()
        val result = SceneBlueprintClient(transport).buildProgressive(
            dsSettings, "摆一盏台灯和茶几", null, Style.SUN, false, {}, { frames += it }
        )
        assertEquals(3, bodies.size)
        assertEquals("disabled", bodies[0].getJSONObject("thinking").getString("type"))
        assertEquals(4096, bodies[0].getInt("max_tokens"))
        assertEquals(2, result.props.count { it.model is Model.CodeMesh })
        assertEquals(4, frames.size)

        SceneBlueprintClient(transport).planPatch(dsSettings, "稍微调亮一点", Style.SUN, result.props)
        assertEquals("disabled", bodies.last().getJSONObject("thinking").getString("type"))
    }

    @Test fun pass2SetDressingRunsPostBlockingWithBatchedDslAndBeatFallback(): Unit = runBlocking {
        val pass1Plan = """{
            "beat":"大厅对话与远景",
            "room":[9,3.5,8],
            "focus":"desk",
            "set_dressing":"桌面台灯、墙角盆栽、边柜与壁挂陈设",
            "nodes":[
                {"id":"lead","name":"接待员","kind":"actor","pose":"STANDOFF","at":[-1.2,0,-1.0]},
                {"id":"desk","name":"前桌","kind":"table","at":[-1.2,0,0.0],"size":[1.6,0.8,0.8]},
                {"id":"door","name":"后门","kind":"door","wall":"back","open_deg":30,"at":[-1.2,0,-4.0],"size":[1.3,2.2,0.2]}
            ],
            "relations":[
                {"kind":"visible","subject":"lead","target":"door"},
                {"kind":"path","subject":"lead","target":"door"}
            ],
            "camera_preset":{"position":[2.2,1.8,5.0],"target":[-0.4,1.1,-1.0],"focal":35}
        }"""
        val pass2Plan = """{
            "nodes":[
                {"id":"lamp","name":"台灯","kind":"mesh","on":"desk","at":[-1.2,0,0.0],"size":[0.25,0.4,0.25],"brief":"小巧黄铜台灯"},
                {"id":"blocker","name":"巨型屏风","kind":"mesh","at":[-1.2,0,-2.0],"size":[3.2,2.0,0.25],"brief":"宽大立式木屏风"},
                {"id":"side_shelf","name":"边柜书架","kind":"shelf","wall":"right","at":[4.0,0,-1.5],"size":[1.6,2.0,0.4]}
            ]
        }"""
        val batchedDsl = """
            === lamp ===
            material(0.8,0.6,0.3)
            translate(0,0.2,0){cylinder(0.12,0.4)}
            === blocker ===
            material(0.4,0.3,0.2)
            translate(0,1.0,0){box(3.2,2.0,0.25)}
        """.trimIndent()
        var httpCalls = 0
        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                httpCalls++
                val sys = body.getJSONArray("messages").getJSONObject(0).getString("content")
                val user = body.getJSONArray("messages").getJSONObject(1).getString("content")
                val reply = when {
                    sys.contains("空间导演") -> pass1Plan
                    sys.contains("片场置景师") -> {
                        assertTrue("post-blocking prompt should list support tabletop", "on 填以下 ID" in user && "desk" in user)
                        assertTrue("post-blocking prompt should list foreground wing coordinates", "左翼=" in user)
                        pass2Plan
                    }
                    "=== id ===" in user -> batchedDsl
                    else -> error("Unexpected request: $sys / $user")
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", reply))
                ))
            }
        }
        val waveFrames = mutableListOf<DirectorPreview>()
        val result = SceneBlueprintClient(transport).buildProgressive(
            AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            "旅店大堂接待台", null, Style.SUN, false, {}, { waveFrames += it },
        )
        // 1 plan + 1 Pass2 plan + 1 single batched Pass2 DSL call = 3 calls total
        assertEquals(3, httpCalls)
        val keys = result.props.mapNotNull { it.direction?.key }
        assertTrue("desk lamp must be dressed onto tabletop", "lamp" in keys)
        assertTrue("right-wall shelf must be placed safely", "side_shelf" in keys)
        assertFalse("sightline blocker must be dropped", "blocker" in keys)
        assertEquals(result.props.size, result.props.map { it.id }.toSet().size)
        assertTrue(result.warnings.isEmpty())
        assertTrue("Pass 2 must emit at least one rising dressing wave before settled final frame",
            waveFrames.any { it.label.startsWith("正在陈设") && it.growingIds.isNotEmpty() })
        assertTrue("final preview frame must settle with empty growingIds",
            waveFrames.last().growingIds.isEmpty())

        // Outdoor actor scene with requirements + omitted set_dressing still triggers Pass 2 via beat fallback
        val outdoorNoDressingPlan = """{
            "requirements":[{"text":"旅人","ids":["lead"],"count":1},{"text":"石凳","ids":["bench"],"count":1}],
            "beat":"户外凉棚与石台",
            "room":null,
            "focus":"lead",
            "nodes":[
                {"id":"lead","name":"旅人","kind":"actor","pose":"STANDOFF","at":[0,0,0]},
                {"id":"bench","name":"石凳","kind":"block","at":[-1.5,0,0],"size":[1.2,0.5,0.5]}
            ],
            "relations":[{"kind":"visible","subject":"camera","target":"lead"}],
            "camera_preset":{"position":[0,1.7,6.5],"target":[0,1.0,0],"focal":24}
        }"""
        val outdoorTransport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val sys = body.getJSONArray("messages").getJSONObject(0).getString("content")
                val reply = when {
                    sys.contains("空间导演") -> outdoorNoDressingPlan
                    sys.contains("片场置景师") -> """{"nodes":[{"id":"rock_side","name":"旁石","kind":"block","at":[3.0,0,-1.0],"size":[0.8,0.6,0.7]}]}"""
                    else -> error("Unexpected call: $sys")
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", reply))
                ))
            }
        }
        val dressedOutdoor = SceneBlueprintClient(outdoorTransport).buildProgressive(
            AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            "户外山顶凉棚", null, Style.SUN, false, {}, {},
        )
        assertTrue(dressedOutdoor.props.any { it.direction?.key == "rock_side" })

        val failingDresserTransport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val sys = body.getJSONArray("messages").getJSONObject(0).getString("content")
                if (sys.contains("空间导演")) {
                    return JSONObject().put("choices", JSONArray().put(
                        JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", pass1Plan))
                    ))
                }
                error("HTTP 500")
            }
        }
        val resilient = SceneBlueprintClient(failingDresserTransport).buildProgressive(
            AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            "旅店大堂接待台", null, Style.SUN, false, {}, {},
        )
        assertTrue(resilient.props.any { it.direction?.key == "desk" })
        assertTrue(resilient.warnings.isEmpty())

        val partialPlan = """{
            "beat":"咖啡馆一角",
            "style":"SUN",
            "room":[8,3.5,7],
            "focus":"lead",
            "set_dressing":"桌上加台灯，右墙加边柜书架",
            "nodes":[
                {"id":"lead","name":"接待员","kind":"actor","pose":"STANDOFF","at":[-1.2,0,-1.0]},
                {"id":"desk","name":"前桌","kind":"table","at":[-1.2,0,0.0],"size":[1.6,0.8,0.8]},
                {"id":"door","name":"后门","kind":"door","wall":"back","open_deg":30,"at":[-1.2,0,-4.0],"size":[1.3,2.2,0.2]},
                {"id":"broken_plant","name":"角盆栽","kind":"mesh","at":[2.5,0,1.5],"size":[0.5,1.2,0.5],"brief":"带浮空枝叶盆栽"}
            ],
            "relations":[{"kind":"visible","subject":"lead","target":"door"}],
            "camera_preset":{"position":[2.2,1.8,5.0],"target":[-0.4,1.1,-1.0],"focal":35}
        }"""
        val partialTransport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val sys = body.getJSONArray("messages").getJSONObject(0).getString("content")
                val user = body.getJSONArray("messages").getJSONObject(1).getString("content")
                val reply = when {
                    sys.contains("空间导演") -> partialPlan
                    sys.contains("片场置景师") -> pass2Plan
                    "=== id ===" in user -> batchedDsl
                    user.contains("浮空枝叶") -> "invalid_syntax("
                    else -> error("Unexpected request: $sys / $user")
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", reply))
                ))
            }
        }
        val partial = SceneBlueprintClient(partialTransport).buildProgressive(
            AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            "咖啡馆一角", null, Style.SUN, false, {}, {},
        )
        val partialKeys = partial.props.mapNotNull { it.direction?.key }
        assertNotNull(partial.draft)
        assertTrue("Pass 2 lamp must survive 1-prop partial draft", "lamp" in partialKeys)
        assertTrue("Pass 2 shelf must survive 1-prop partial draft", "side_shelf" in partialKeys)
    }

    @Test fun omittedBehindTriggersPlanRepairAndMeshStageContextClarifiesAxesAndWallMount(): Unit = runBlocking {
        val missingBehind = """{
            "beat":"客人背后是入口",
            "room":[9,3.6,8],
            "focus":"guest",
            "set_dressing":"",
            "nodes":[
                {"id":"receptionist","name":"接待员","kind":"actor","pose":"STANDOFF","at":[-0.6,0,-1.6]},
                {"id":"guest","name":"客人","kind":"actor","pose":"STANDOFF","at":[-0.6,0,0.9]},
                {"id":"entrance","name":"入口","kind":"door","wall":"back","at":[-0.6,0,-4.75]}
            ],
            "relations":[{"kind":"facing","subject":"guest","target":"receptionist"}]
        }"""
        val fixedBehind = """{
            "beat":"客人背后是入口",
            "room":[9,3.6,8],
            "focus":"guest",
            "set_dressing":"",
            "nodes":[
                {"id":"receptionist","name":"接待员","kind":"actor","pose":"STANDOFF","at":[-0.6,0,0.9]},
                {"id":"guest","name":"客人","kind":"actor","pose":"STANDOFF","at":[-0.6,0,-1.6]},
                {"id":"car","name":"展车","kind":"mesh","at":[2.2,0,-1.0],"size":[4.4,1.45,1.9],"brief":"展台轿车"},
                {"id":"toolwall","name":"工具挂墙","kind":"mesh","wall":"left","at":[-4.85,1.0,-0.75],"size":[0.12,1.6,3.2],"brief":"工具洞洞板"},
                {"id":"entrance","name":"入口","kind":"door","wall":"back","at":[-0.6,0,-4.75]}
            ],
            "relations":[
                {"kind":"facing","subject":"guest","target":"receptionist"},
                {"kind":"behind","subject":"entrance","target":"guest"}
            ]
        }"""
        val repairPrompts = mutableListOf<String>()
        val meshContexts = mutableListOf<String>()
        val client = SceneBlueprintClient(object : AiTransport by ArkTransport {
            var planCalls = 0
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val msgs = body.getJSONArray("messages")
                val sys = msgs.getJSONObject(0).getString("content")
                val reply = when {
                    sys.contains("空间导演") -> {
                        if (++planCalls == 1) missingBehind else {
                            repairPrompts += msgs.getJSONObject(msgs.length() - 1).getString("content")
                            fixedBehind
                        }
                    }
                    sys.contains("白模道具") -> {
                        meshContexts += sys
                        val prompt = msgs.getJSONObject(1).getString("content")
                        if ("轿车" in prompt) "box(4.4,1.45,1.9)" else "box(3.2,1.6,0.12)"
                    }
                    else -> """{"nodes":[]}"""
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", reply))
                ))
            }
        })
        val built = client.buildProgressive(
            AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            "旅店前台，客人背后是入口", null, Style.SUN, false, {}, {},
        )
        assertEquals(1, repairPrompts.size)
        assertTrue(repairPrompts.single(), "behind" in repairPrompts.single())
        assertTrue(meshContexts.any { "严禁加 rotate(0,90,0)" in it })
        assertTrue(meshContexts.any { "从背板内部 z=0 伸出" in it })
        assertFalse(built.warnings.any { "背后" in it })
    }
}
