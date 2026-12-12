package com.lensstage.app

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import com.lensstage.app.render.Shutter
import com.lensstage.app.state.SetState
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DirectorGraphDeviceTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val cafe = """{
        "beat":"客人坐在咖啡桌旁等人","room":[8,3,7],"focus":"guest",
        "nodes":[
            {"id":"guest","name":"客人","kind":"actor","pose":"SEATED","at":[-0.9,0,-1]},
            {"id":"entry","name":"店门","kind":"door","wall":"back","at":[1,0,-3]},
            {"id":"table","name":"咖啡桌","kind":"table","at":[0.5,0,-0.3]},
            {"id":"light","name":"落地灯","kind":"mesh","at":[-2.6,0,-1],"size":[0.8,2,0.8]},
            {"id":"counter","name":"吧台","kind":"mesh","at":[2.6,0,-1],"size":[1.4,1.2,0.8]}
        ],
        "relations":[{"kind":"frame","subject":"light","target":"counter"}],
        "camera_preset":{"position":[0,2,6],"target":[0,1,-1],"focal":24}
    }"""
    private val light = """
        material(.3,.25,.2)
        stack(overlap=0) {
            cylinder(.36,.36,.1,24)
            cylinder(.06,.06,1.4,16)
            material(.9,.65,.3)
            cylinder(.4,.24,.5,24)
        }
    """.trimIndent()
    private val counter = """
        stack(overlap=0) {
            material(.3,.18,.1)
            box(1.2,1.1,.7)
            material(.85,.8,.7)
            box(1.4,.1,.8)
        }
    """.trimIndent()

    private suspend fun buildCafe(previews: MutableList<DirectorPreview>): SetState {
        val replies = listOf(cafe, light, counter).iterator()
        val transport = object : AiTransport {
            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected GET")
            override suspend fun download(url: String): ByteArray = error("Unexpected download")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected edit")

            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("chat/completions", route)
                assertTrue("Unexpected extra model request", replies.hasNext())
                val message = JSONObject().put("content", replies.next())
                return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message)))
            }
        }
        val result = SceneBlueprintClient(transport).buildProgressive(
            AiSettings(llmKey = "fixture"), "咖啡馆，客人坐在桌旁，落地灯和吧台同框",
            null, Style.SUN, false, {}, { previews.add(it) }
        )
        assertFalse(replies.hasNext())
        assertNull(result.fallbackReason)
        val setup = requireNotNull(result.camera)
        return SetState(props = result.props, camera = setup.camera, focal = setup.focal, style = result.style)
    }

    private fun SetState.node(key: String) = props.single { it.direction?.key == key }

    @Test fun previewsKeepIdentityAndBothMeshesReachTheShutter(): Unit = runBlocking {
        val previews = mutableListOf<DirectorPreview>()
        val state = buildCafe(previews)
        val lightId = state.node("light").id
        val counterId = state.node("counter").id
        assertEquals(4, previews.size)
        val ids = state.props.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        for (preview in previews) {
            assertEquals(ids, preview.props.map { it.id })
            assertEquals(state.props.map { it.direction?.key }, preview.props.map { it.direction?.key })
        }
        assertEquals(setOf(lightId), previews[1].growingIds)
        assertEquals(setOf(counterId), previews[2].growingIds)
        assertTrue(previews.last().growingIds.isEmpty())
        assertEquals(state.props, previews.last().props)
        assertEquals(Asset.SEATED, (state.node("guest").model as Model.Stock).asset)
        assertTrue(state.node("table").model is Model.CodeMesh)
        assertEquals(light, (state.node("light").model as Model.CodeMesh).code)
        assertEquals(counter, (state.node("counter").model as Model.CodeMesh).code)

        val shell = state.props.filter { it.buildRole == BuildRole.SHELL }
        assertEquals(3, shell.size)
        val architecture = (shell + state.node("entry")).map(::SightProp)
        fun blocked(x: Float) = architecture.any { it.blocks(V3(x, 1f, -3f), V3(x, 1f, -5f)) }
        assertFalse("Doorway filled in", blocked(1f))
        assertTrue("Missing wall beside the door", blocked(0f))

        suspend fun expose(scene: SetState): IntArray {
            val guide = Shutter.shoot(ctx, scene, SystemClock.elapsedRealtimeNanos())
            val image = checkNotNull(BitmapFactory.decodeFile(guide.file.path))
            try {
                assertEquals(1024, image.width)
                assertEquals(576, image.height)
                return IntArray(image.width * image.height).also {
                    image.getPixels(it, 0, image.width, 0, 0, image.width, image.height)
                }
            } finally {
                image.recycle()
            }
        }
        val full = expose(state)
        for (id in listOf(lightId, counterId)) {
            val without = expose(state.copy(props = state.props.filterNot { it.id == id }))
            assertTrue("Mesh #$id absent from guide", full.indices.count { full[it] != without[it] } > 500)
        }
    }

    @Test fun selectedMeshProducesFourInMemoryReviewViews(): Unit = runBlocking {
        val state = buildCafe(mutableListOf())
        val review = Shutter.previewReview(ctx, state.copy(selected = state.node("counter").id))
        assertTrue(review.imageCode.matches(Regex("[0-9]{6}")))
        val sheet = checkNotNull(BitmapFactory.decodeByteArray(review.jpeg, 0, review.jpeg.size))
        try {
            assertEquals(1024, sheet.width)
            assertEquals(686, sheet.height)
            // Skip header and view labels so they cannot make an empty tile pass.
            for (top in listOf(80, 398)) for (left in listOf(0, 512)) {
                val colors = mutableSetOf<Int>()
                for (y in 8 until 288 step 8) for (x in 8 until 512 step 8) {
                    colors.add(sheet.getPixel(left + x, top + y))
                }
                assertTrue("Empty review view at ($left, $top)", colors.size > 16)
            }
        } finally {
            sheet.recycle()
        }
    }
}
