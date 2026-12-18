package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import com.lensstage.app.render.reviewRect
import com.lensstage.app.render.reviewViews
import com.lensstage.app.state.checkLayoutAdjustment
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MeshReviewTest {
    @Test fun layoutReviewPreservesFloorAndTableContacts() {
        val table = Prop(0, CodeCadEngine.compileToModel("桌", "box(1,0.75,1)").first, V3())
        val cup = Prop(1, CodeCadEngine.compileToModel("杯", "box(0.1,0.1,0.1)").first, V3(y = .75f))
        val scene = listOf(table, cup)
        fun checkMove(vararg changes: PropUpdate) {
            checkLayoutAdjustment(scene, ScenePatch(updates = changes.toList()).apply(scene))
        }
        val slide = V3(x = 1f)
        checkMove(PropUpdate(0, slide), PropUpdate(1, slide))
        assertThrows(IllegalStateException::class.java) { checkMove(PropUpdate(0, slide)) }
        assertThrows(IllegalStateException::class.java) { checkMove(PropUpdate(1, V3(y = -.08f))) }
        assertThrows(IllegalStateException::class.java) { checkMove(PropUpdate(0, V3(y = .15f))) }
    }

    private val direct = AiSettings(llmKey = "llm-test", vision = "deepseek-flash", key = "media-test")
    private val sheet = ReviewSheet(byteArrayOf(1, 2, 3), "347192")

    private class Fake(val code: String, val fix: String) : AiTransport by ArkTransport {
        var calls = 0
        override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
            calls++
            assertEquals("https://api.deepseek.com", settings.base)
            assertEquals("llm-test", settings.key)
            assertEquals("deepseek-flash", settings.vision)
            assertEquals("chat/completions", route)
            assertEquals("deepseek-flash", body.getString("model"))
            assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
            val messages = body.getJSONArray("messages")
            assertEquals(1, messages.length())
            val parts = messages.getJSONObject(0).getJSONArray("content")
            assertEquals(2, parts.length())
            assertEquals("data:image/jpeg;base64,AQID", parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
            for (secret in listOf("347192", "llm-test", "media-test")) assertFalse(body.toString().contains(secret))
            val answer = JSONObject().put("code", code).put("finding", "左侧横梁断开").put("suggestion", fix)
            val message = JSONObject().put("content", answer.toString())
            return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message)))
        }
    }

    @Test fun verifiedReplyProvidesOnlyASuggestionWithNoFollowup() = runBlocking {
        val fake = Fake(sheet.imageCode, "连接左侧横梁与立柱")
        val result = MeshReviewClient(fake).evaluate(direct, sheet)
        assertEquals("左侧横梁断开", result.finding)
        assertEquals("连接左侧横梁与立柱", result.suggestion)
        assertEquals(1, fake.calls)
    }

    @Test fun defaultChatKeyIsUsedForFlashOnlyDuringExplicitReview() = runBlocking {
        val config = AiSettings(llmKey = "llm-test", key = "media-test")
        val fake = Fake(sheet.imageCode, "")
        assertEquals("deepseek-flash", reviewProvider(config))
        assertEquals(0, fake.calls)
        assertEquals("", MeshReviewClient(fake).evaluate(config, sheet).suggestion)
        assertEquals(1, fake.calls)
        assertEquals("deepseek-chat", config.forLlm().vision)
    }

    @Test fun rejectMissingImageAndOverlongInstructions() {
        for (fake in listOf(Fake("123456", "改模"), Fake(sheet.imageCode, "改".repeat(161)))) {
            assertThrows(RuntimeException::class.java) { runBlocking { MeshReviewClient(fake).evaluate(direct, sheet) } }
            assertEquals(1, fake.calls)
        }
    }

    @Test fun mediaKeysUnknownModelsTrialsAndProxyHostsAreNeverUsed() {
        val fake = Fake(sheet.imageCode, "")
        val invalid = listOf(
            AiSettings(key = "only-media", vision = "deepseek-flash"),
            AiSettings(llmKey = "key", vision = "deepseek-reasoner"),
            AiSettings(llmKey = "key", llmBase = "https://api.openai.com/v1", vision = "gpt-4o"),
            AiSettings(llmKey = "key", llmBase = "https://api.deepseek.com:8443"),
            AiSettings(llmKey = "key", llmBase = "https://api.deepseek.com/proxy"),
            AiSettings(llmKey = "key", llmBase = "https://api.deepseek.com.invalid", vision = "deepseek-flash"),
            AiSettings(mediaProvider = MediaProvider.TRIAL, trialBase = "https://example.org", trialClientId = "trial",
                vision = "deepseek-flash")
        )
        for (settings in invalid) {
            assertNull(reviewProvider(settings))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { MeshReviewClient(fake).evaluate(settings, sheet) }
            }
        }
        assertEquals(0, fake.calls)
    }

    @Test fun reviewAxesFitAllGeometryAndIgnoreLightingFixtures() {
        val parts = listOf(stock(1, Asset.STANDOFF, V3(-4f, 0f, -2f)),
            stock(2, Asset.ARCH, V3(3f, 0f, 4f), 57f))
        val shot = CameraSetup(Camera(V3(1f, 2f, 7f), 12f, -3f, 4f), 85)
        val views = reviewViews(parts, shot)
        assertEquals(views, reviewViews(parts + stock(3, Asset.CYAN, V3(100f, 12f, 100f)), shot))
        assertEquals(shot, views.first())
        assertEquals(4, views.size)
        assertEquals(90f, views[2].camera.yaw, .01f)
        assertEquals(-90f, views[3].camera.pitch, .01f)
        for (view in views.drop(1)) for (prop in parts) {
            val rect = checkNotNull(reviewRect(propBounds(prop), view))
            assertTrue(rect.left > 0 && rect.right < 1 && rect.top > 0 && rect.bottom < 1)
        }
        assertNull(reviewRect(Bounds3(V3(z = 1f), V3(1f, 1f, 2f)), CameraSetup(Camera(V3()))))
    }

    @Test fun scoredReviewAndRepairGatesPreventRegressions() = runBlocking {
        val high = ScoredMeshReview(86f, 88, 82, "轮廓完整", "微调桌撑")
        assertFalse(shouldTriggerAutoRepair(high))
        val low = ScoredMeshReview(46.25f, 45, 35, "缺少前叉和排气管", "补足前叉和排气管")
        assertTrue(shouldTriggerAutoRepair(low))

        val improved = ScoredMeshReview(70.5f, 72, 58, "已补足前叉", "")
        assertTrue(shouldAcceptRepair(low, improved))
        assertFalse(shouldAcceptRepair(high, ScoredMeshReview(84f, 88, 78, "略有穿插", "")))
        assertFalse(
            shouldAcceptRepair(
                ScoredMeshReview(77f, 78, 72, "表盘较薄", "加厚表框"),
                ScoredMeshReview(67f, 58, 62, "视窗被遮", ""),
            )
        )

        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("deepseek-flash", body.getString("model"))
                assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
                val ans = JSONObject()
                    .put("code", sheet.imageCode)
                    .put("intent", 82)
                    .put("geometry", 78)
                    .put("composition", 80)
                    .put("readability", 84)
                    .put("finding", "主体可读")
                    .put("suggestion", "")
                return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", ans.toString()))))
            }
        }
        val proSettings = AiSettings(llmKey = "llm-test", vision = "deepseek-v4-pro")
        assertEquals("deepseek-flash", reviewProvider(proSettings))
        val scored = MeshReviewClient(transport).evaluateScored(proSettings, sheet, "复古摩托车")
        assertTrue(scored.score in 80f..82f)
        assertFalse(shouldTriggerAutoRepair(scored))
    }

    @org.junit.Test
    fun standaloneAndLayoutReviewViewsMatchExpectedGeometry() {
        val code = """
            material(0.55, 0.36, 0.18)
            translate(0, 0.4, 0) { box(0.8, 0.8, 0.8) }
        """.trimIndent()
        val model = com.lensstage.app.domain.CodeCadEngine.compileToModel("木箱", code).first
        val modelViews = com.lensstage.app.render.standaloneModelViews(model)
        assertEquals(4, modelViews.size)
        assertEquals(35, modelViews[0].focal)
        assertEquals(listOf(50, 50, 50), modelViews.drop(1).map { it.focal })
        assertEquals(0f, modelViews[1].camera.yaw, .01f)
        assertEquals(90f, modelViews[2].camera.yaw, .01f)
        assertEquals(-90f, modelViews[3].camera.pitch, .01f)
        val center = com.lensstage.app.domain.propBounds(com.lensstage.app.domain.Prop(1, model, com.lensstage.app.domain.V3())).center
        val uv = com.lensstage.app.render.reviewPoint(center, modelViews[0])
        org.junit.Assert.assertNotNull(uv)
        assertEquals(.5f, uv!!.first, .02f)
        assertEquals(.5f, uv.second, .02f)

        val current = com.lensstage.app.domain.CameraSetup(
            com.lensstage.app.domain.Camera(com.lensstage.app.domain.V3(0f, 1.5f, 4f), 0f, -10f),
            24,
        )
        val props = listOf(
            com.lensstage.app.domain.Prop(
                1,
                com.lensstage.app.domain.Model.Stock(com.lensstage.app.domain.Asset.ARCH),
                com.lensstage.app.domain.V3(),
                buildRole = com.lensstage.app.domain.BuildRole.SHELL,
            ),
            com.lensstage.app.domain.Prop(2, model, com.lensstage.app.domain.V3(-1f, 0f, 0f), buildRole = com.lensstage.app.domain.BuildRole.HERO),
            com.lensstage.app.domain.stock(3, com.lensstage.app.domain.Asset.REACH, com.lensstage.app.domain.V3(1f, 0f, .5f)),
            com.lensstage.app.domain.stock(4, com.lensstage.app.domain.Asset.AMBER, com.lensstage.app.domain.V3(-2f, 2f, 2f)),
        )
        val layoutViews = com.lensstage.app.render.layoutReviewViews(props, current)
        assertEquals(4, layoutViews.size)
        assertEquals(current, layoutViews[0])
        assertEquals(-90f, layoutViews[1].camera.pitch, .01f)
        assertEquals(28f, layoutViews[2].camera.yaw, .01f)
        assertEquals(-32f, layoutViews[2].camera.pitch, .01f)
        assertEquals(-28f, layoutViews[3].camera.yaw, .01f)
        assertEquals(-32f, layoutViews[3].camera.pitch, .01f)
    }

    @org.junit.Test
    fun evaluateLayoutClampsFiltersAndGatesPatches() = kotlinx.coroutines.runBlocking {
        val model = com.lensstage.app.domain.CodeCadEngine.compileToModel(
            "桌面",
            "material(0.55, 0.36, 0.18)\ntranslate(0, 0.4, 0) { box(1.0, 0.8, 1.0) }",
        ).first
        val props = listOf(
            com.lensstage.app.domain.Prop(
                1,
                com.lensstage.app.domain.Model.Stock(com.lensstage.app.domain.Asset.ARCH),
                com.lensstage.app.domain.V3(),
                buildRole = com.lensstage.app.domain.BuildRole.SHELL,
            ),
            com.lensstage.app.domain.Prop(2, model, com.lensstage.app.domain.V3(), buildRole = com.lensstage.app.domain.BuildRole.HERO),
            com.lensstage.app.domain.stock(3, com.lensstage.app.domain.Asset.REACH, com.lensstage.app.domain.V3(1f, 0f, 0f)),
        )
        val payload = """
            {"code":"123456","score":64,"finding":"2号偏移过大，3号需要朝向调整","updates":[
              {"id":1,"dx":0.8,"dy":0.0,"dz":0.0},
              {"id":99,"dx":0.8,"dy":0.0,"dz":0.0},
              {"id":2,"dx":0.01,"dy":0.0,"dz":0.0,"dyaw":1.0,"scale":1.01},
              {"id":2,"dx":2.4,"dy":0.9,"dz":-2.1,"dyaw":210.0,"scale":2.0},
              {"id":3,"dx":-0.3,"dy":0.1,"dz":0.4,"dyaw":-45.0,"scale":0.5}
            ]}
        """.trimIndent()
        val transport = object : com.lensstage.app.ai.AiTransport {
            override suspend fun get(settings: AiSettings, route: String) = org.json.JSONObject()
            override suspend fun post(settings: AiSettings, route: String, body: org.json.JSONObject) =
                org.json.JSONObject().put(
                    "choices",
                    org.json.JSONArray().put(
                        org.json.JSONObject().put("message", org.json.JSONObject().put("content", payload)),
                    ),
                )
            override suspend fun download(url: String) = ByteArray(0)
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray) = org.json.JSONObject()
        }
        val settings = AiSettings(llmKey = "llm-test", vision = "deepseek-chat")
        val sheet = ReviewSheet(byteArrayOf(1, 2, 3), "123456")
        val reviewed = MeshReviewClient(transport).evaluateLayout(settings, sheet, props, "雨夜对峙")
        assertEquals(64f, reviewed.score, .01f)
        assertEquals(2, reviewed.updates.size)
        val u2 = reviewed.updates[0]
        assertEquals(2, u2.id)
        assertEquals(1.5f, u2.delta.x, .001f)
        assertEquals(.4f, u2.delta.y, .001f)
        assertEquals(-1.5f, u2.delta.z, .001f)
        assertEquals(180f, u2.deltaYaw, .001f)
        assertEquals(1.4f, u2.scaleMultiplier, .001f)
        val u3 = reviewed.updates[1]
        assertEquals(3, u3.id)
        assertEquals(.7f, u3.scaleMultiplier, .001f)
        assertTrue(com.lensstage.app.ai.shouldTriggerLayoutPatch(reviewed))

        val mismatch = runCatching {
            MeshReviewClient(transport).evaluateLayout(settings, ReviewSheet(byteArrayOf(1, 2, 3), "654321"), props)
        }
        assertTrue(mismatch.isFailure)

        assertFalse(
            com.lensstage.app.ai.shouldTriggerLayoutPatch(
                com.lensstage.app.ai.LayoutReviewResult(82f, "布局自然", reviewed.updates),
            ),
        )
        assertFalse(
            com.lensstage.app.ai.shouldTriggerLayoutPatch(
                com.lensstage.app.ai.LayoutReviewResult(60f, "布局自然", emptyList()),
            ),
        )
        assertTrue(com.lensstage.app.ai.shouldAcceptLayoutPatch(65f, 70f, 1, 1))
        assertFalse(com.lensstage.app.ai.shouldAcceptLayoutPatch(65f, 69f, 1, 1))
        assertFalse(com.lensstage.app.ai.shouldAcceptLayoutPatch(65f, 80f, 1, 2))
        assertTrue(com.lensstage.app.ai.shouldAcceptLayoutPatch(65f, 72f, 2, 1))
    }

    @org.junit.Test
    fun directionIntentsResolveValidActorAndCameraLinks() {
        val lead = com.lensstage.app.domain.stock(10, com.lensstage.app.domain.Asset.STANDOFF, com.lensstage.app.domain.V3()).copy(
            direction = com.lensstage.app.domain.DirectionTag(
                key = "lead",
                beat = "对峙",
                links = listOf(
                    com.lensstage.app.domain.DirectionLink("face", "hero"),
                    com.lensstage.app.domain.DirectionLink("camera_frame", "lead"),
                    com.lensstage.app.domain.DirectionLink("avoid", "missing"),
                    com.lensstage.app.domain.DirectionLink("", "hero"),
                ),
            ),
        )
        val hero = com.lensstage.app.domain.stock(20, com.lensstage.app.domain.Asset.REACH, com.lensstage.app.domain.V3(1f, 0f, 0f)).copy(
            direction = com.lensstage.app.domain.DirectionTag(key = "hero", beat = "对峙", links = emptyList()),
        )
        val intents = com.lensstage.app.ai.directionIntents(listOf(lead, hero))
        assertEquals(
            listOf(
                com.lensstage.app.domain.BlockingIntent("face", 10, 20, null),
                com.lensstage.app.domain.BlockingIntent("frame", -1, 10, null),
            ),
            intents,
        )
    }

    @Test
    fun trialAndVertexProxyUseGeminiReviewModelWithoutDirectKey() = runBlocking {
        val trial = AiSettings(
            mediaProvider = MediaProvider.TRIAL,
            trialBase = "https://lensstage-vertex-proxy-456258589684.us-central1.run.app",
            trialClientId = "trial-device-01",
        )
        assertEquals("gemini-3-flash-preview", reviewProvider(trial))
        val trialTransport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("https://lensstage-vertex-proxy-456258589684.us-central1.run.app/v1", settings.base)
                assertEquals("", settings.key)
                assertEquals("trial-device-01", settings.trialClientId)
                assertEquals("chat/completions", route)
                assertEquals("gemini-3-flash-preview", body.getString("model"))
                assertFalse(body.has("thinking"))
                val ans = JSONObject().put("code", sheet.imageCode).put("finding", "结构清晰").put("suggestion", "")
                return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", ans.toString()))))
            }
        }
        assertEquals("结构清晰", MeshReviewClient(trialTransport).evaluate(trial, sheet).finding)

        val proxyToken = "proxy-token-0123456789abcdefghijklmnop"
        val proxy = AiSettings(
            mediaProvider = MediaProvider.VERTEX_PROXY,
            vertexProxy = VertexProxySettings("https://proxy.example.com", proxyToken),
        )
        assertEquals("gemini-3-flash-preview", reviewProvider(proxy))
        val proxyTransport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("https://proxy.example.com/v1", settings.base)
                assertEquals(proxyToken, settings.key)
                assertEquals("chat/completions", route)
                assertEquals("gemini-3-flash-preview", body.getString("model"))
                assertFalse(body.has("thinking"))
                val ans = JSONObject().put("code", sheet.imageCode).put("finding", "间距匀称").put("suggestion", "")
                return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", ans.toString()))))
            }
        }
        assertEquals("间距匀称", MeshReviewClient(proxyTransport).evaluate(proxy, sheet).finding)
    }
}
