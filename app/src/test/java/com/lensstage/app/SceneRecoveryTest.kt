package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SceneRecoveryTest {
    private val online = AiSettings(key = "mock")
    private class Fake(private val reply: (Int) -> String) : AiTransport by ArkTransport {
        var requests = 0
        override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
            val message = JSONObject().put("content", reply(++requests))
            return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message)))
        }
    }

    @Test fun explicitOfflinePreviewAndOnlineFailuresAreDistinguishable() = runBlocking {
        val client = SceneBlueprintClient(Fake { error("HTTP 503") })
        assertNotNull(client.build(AiSettings(), "海边展台", null, Style.SUN).fallbackReason)
        val failure = runCatching { client.build(online, "海边展台", null, Style.SUN) }.exceptionOrNull()
        assertTrue(failure is CustomMeshUnavailable && failure.reason == "HTTP 503")
        val replies = Fake { n ->
            if (n == 1) """{"stage_shell":{"type":"plaza"},"hero":{"brief":"大风车"}}""" else "box(1,)"
        }
        val invalid = runCatching {
            SceneBlueprintClient(replies).build(online, "大风车", null, Style.SUN)
        }.exceptionOrNull()
        assertTrue(invalid is CustomMeshUnavailable && invalid.reason.contains("第 1 行"))
        // Plan, first model, one identical failure. A duplicate must not consume another repair.
        assertEquals(3, replies.requests)
    }

    @Test fun unknownInvalidOrUnplaceableDressingCannotDisappearFromAnOnlinePlan() = runBlocking {
        for (item in listOf(
            """{"asset":"UNKNOWN","position":[1,0,1]}""",
            """{"asset":"TABLE","position":[0,0]}""",
            """{"asset":"TABLE","position":[0,0,0],"rotation":[0]}""",
            """{"asset":"GLANCE","position":[0,0,-1.8]}"""
        )) {
            val mock = Fake { n ->
                if (n == 1) """{"hero":{"brief":"实心展台"},"props":[$item]}""" else "box(6,2,6)"
            }
            val failure = runCatching {
                SceneBlueprintClient(mock).build(online, "展厅", null, Style.SUN)
            }.exceptionOrNull()
            assertTrue("$item -> $failure", failure is CustomMeshUnavailable)
            if (item.contains("GLANCE")) {
                assertTrue(failure?.message.orEmpty().contains("空位"))
            } else assertEquals(1, mock.requests)
        }
    }

    @Test fun unsupportedReferenceOnlyRequestDoesNotSpendAPlanningCall() = runBlocking {
        val mock = Fake { error("unexpected request") }
        val config = AiSettings(base = "https://api.deepseek.com", key = "mock")
        val failure = runCatching {
            SceneBlueprintClient(mock).build(config, "", byteArrayOf(1), Style.SUN)
        }.exceptionOrNull()
        assertTrue(failure is CustomMeshUnavailable && failure.reason.contains("参考图"))
        assertEquals(0, mock.requests)
    }

    @Test fun failedRefinementKeepsEveryLocalEditAtomicAndSuccessfulOnesUndoSeparately() = runBlocking {
        val store = LensStageStore
        fun model(code: String) = CodeCadEngine.compileToModel("展台", code).first
        val initial = model("box(1,1,1)")
        val failed = CodeCadClient(Fake { error("HTTP 503") }).refine(online, initial.title, initial.code, "加高")
        assertEquals(initial, failed.model)
        assertTrue(failed.unchangedNotice().contains("HTTP 503"))
        try {
            store.applyBlueprint(listOf(
                Prop(0, initial, V3(), buildRole = BuildRole.HERO),
                stock(1, Asset.GLANCE, V3(2f, 0f, 0f)),
                stock(2, Asset.AMBER, V3(-2f, 3f, 2f))
            ), "展台", Style.SUN, CameraSetup(Camera(V3(0f, 2f, 5f)), 50))
            val base = store.state.value
            val patch = ScenePatch(lightScale = .5f, refineHero = "加高")
            val stale = ScenePatch(lightScale = .5f, updates = listOf(PropUpdate(-99, V3(1f))))
            assertTrue(runCatching { store.applyScenePatch(base, stale) }.isFailure)
            assertTrue(runCatching { store.applyScenePatch(base, patch, base.selected to failed.model) }.isFailure)
            assertTrue(runCatching { store.replaceSelectedModel(base, model("box(6,1,1)")) }.isFailure)
            assertTrue(runCatching { store.replaceSelectedModel(base, model("box(1,10,1)")) }.isFailure)
            assertSame(base, store.state.value)
            assertTrue(store.replaceSelectedModel(base, model("box(1,1.5,1)")))
            val first = store.state.value
            assertFalse(store.replaceSelectedModel(base, initial))
            assertTrue(store.replaceSelectedModel(first, model("box(1,2,1)")))
            val second = store.state.value
            assertSame(base.props[1], second.props[1])
            assertSame(base.props[2], second.props[2])
            assertEquals(base.camera, second.camera)
            assertEquals(base.focal, second.focal)
            store.undo()
            assertEquals(first.props, store.state.value.props)
            store.undo()
            assertEquals(base.props, store.state.value.props)
            store.redo()
            assertEquals(first.props, store.state.value.props)
        } finally {
            store.resetSet()
        }
    }
}
