package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.SetState
import com.lensstage.app.state.continuityAnchorPath
import com.lensstage.app.state.exposurePrompt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class Wave1MediaTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1)
    private val response = JSONObject("""{"data":[{"b64_json":"AQID"}]}""")

    private fun sampleFrame(guide: File) = Still("start", 1, 24, Style.RAIN, "A courtyard.", Camera(), "Frame.", guide, 1.0)
    private fun fixture() = Files.createTempDirectory("lensstage-media-test").toFile()

    private open inner class Transport : AiTransport {
        override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected GET")
        override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject = error("Unexpected POST")
        override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject = error("Unexpected edit")
        override suspend fun download(url: String): ByteArray = error("Unexpected download")
    }

    @Test fun filmPromptDescribesArtDirectionLightsActorsAndAction() {
        val props = listOf(stock(1, Asset.KNEEL, V3(-1f, 0f, 2f)), stock(2, Asset.REACH, V3(1f, 0f, -2f)),
            stock(3, Asset.AMBER, V3(-1f, 2f, 0f)), stock(4, Asset.CYAN, V3(2f, 3f, 0f)))
        val prompt = filmPrompt(props, Camera(), 24, Style.RAIN, "Courtyard.",
            customStylePrompt = " Watercolor; linen costumes. ", shotActionPrompt = " The actor opens the gate. ", hasContinuityAnchor = true)
        assertTrue(prompt.contains("Watercolor; linen costumes."))
        assertFalse(prompt.contains(Style.RAIN.direction))
        assertTrue(prompt.contains("The actor opens the gate."))
        assertTrue(prompt.contains("Key light camera-left"))
        assertTrue(prompt.contains("Secondary/rim light camera-right"))
        assertTrue(prompt.contains("CAST LOCK. Exactly two adult performers total."))
        assertTrue(prompt.contains("(kneel pose), visible bounds x="))
        assertTrue(prompt.contains("camera-left foreground"))
        assertTrue(prompt.contains("(reach pose), visible bounds x="))
        assertTrue(prompt.contains("camera-right background"))
        assertTrue(prompt.contains(CONTINUITY_DIRECTION))
        assertTrue(filmPrompt(emptyList(), Camera(), 24, Style.RAIN, "").contains("Soft ambient light."))
        assertTrue(filmPrompt(listOf(props[2].copy(lamp = Lamp(Gel.WARM, 0f))), Camera(), 24, Style.RAIN, "").contains("Soft ambient light."))
    }

    @Test fun arkLoadsLocalCastAndAssetContinuityInOrder() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val cast = File(dir, "cast.png").apply { writeBytes(png + 1.toByte()) }
        val transport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("images/generations", route)
                val references = body.getJSONArray("image")
                assertEquals(3, references.length())
                assertTrue(references.getString(1).startsWith("data:image/png;base64,"))
                assertArrayEquals(cast.readBytes(), Base64.getDecoder().decode(references.getString(1).substringAfter(',')))
                assertArrayEquals(jpeg, Base64.getDecoder().decode(references.getString(2).substringAfter(',')))
                assertTrue(body.getString("prompt").contains(CONTINUITY_DIRECTION))
                return response
            }
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), ImageGeneratorClient(transport).render(
            AiSettings(), sampleFrame(guide), cast.absolutePath, "asset:anchor.jpg"
        ) { asset -> assertEquals("anchor.jpg", asset); jpeg })
        assertFalse(SetState(castImagePath = cast.absolutePath).exposurePrompt(null).contains("Navy trench coat"))
    }

    @Test fun arkCompatibleEditAddsThirdMultipartImageAndFallsBackToBuiltInCast() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val anchor = File(dir, "anchor.png").apply { writeBytes(png + 3.toByte()) }
        val transport = object : Transport() {
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray, continuity: ByteArray?): JSONObject {
                assertArrayEquals(jpeg, cast)
                assertArrayEquals(anchor.readBytes(), continuity)
                val body = ArkTransport.editPayload("test-boundary", settings.image, prompt, guide, cast, continuity).toString(Charsets.ISO_8859_1)
                assertEquals(3, Regex("image\\[\\]").findAll(body).count())
                assertTrue(body.contains("filename=\"continuity.png\""))
                assertTrue(body.contains(CONTINUITY_DIRECTION))
                return response
            }
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), ImageGeneratorClient(transport).render(
            AiSettings(edits = true), sampleFrame(guide), File(dir, "missing.jpg").path, anchor.path
        ) { asset -> assertEquals(Style.RAIN.asset("cast"), asset); jpeg })
    }

    @Test fun geminiSendsCustomCastAndContinuityInSeparateInlineParts() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val cast = File(dir, "cast.png").apply { writeBytes(png + 1.toByte()) }
        val anchor = File(dir, "anchor.jpg").apply { writeBytes(jpeg) }
        val vertex = VertexMediaClient(VertexTransport { _, _, body ->
            val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            assertEquals(4, parts.length())
            assertTrue(parts.getJSONObject(0).getString("text").contains(CONTINUITY_DIRECTION))
            listOf(guide, cast, anchor).forEachIndexed { index, file ->
                val inline = parts.getJSONObject(index + 1).getJSONObject("inlineData")
                assertEquals(mediaImageMime(file.readBytes()), inline.getString("mimeType"))
                assertArrayEquals(file.readBytes(), Base64.getDecoder().decode(inline.getString("data")))
            }
            JSONObject("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"iVBORw=="}}]}}]}""")
        })
        val settings = AiSettings(mediaProvider = MediaProvider.VERTEX, vertex = VertexMediaSettings(project = "lensstage-test"))
        assertArrayEquals(png, ImageGeneratorClient(vertex = vertex).render(settings, sampleFrame(guide), cast.path, anchor.path) { error(it) })
    }

    @Test fun explicitlySelectedBuiltInCastIsIndependentOfSceneStyle() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val transport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals(2, body.getJSONArray("image").length())
                assertFalse(body.getString("prompt").contains(CONTINUITY_DIRECTION))
                return response
            }
        }
        val scene = SetState(style = Style.RAIN, builtInCastStyle = Style.SUN)
        val frame = sampleFrame(guide).copy(prompt = scene.exposurePrompt("asset:missing.jpg"))
        assertTrue(frame.prompt.contains(Style.SUN.direction))
        assertArrayEquals(byteArrayOf(1, 2, 3), ImageGeneratorClient(transport).render(
            AiSettings(), frame, null, "asset:missing.jpg", scene.builtInCastStyle
        ) { asset ->
            if (asset == "missing.jpg") throw java.io.FileNotFoundException(asset)
            assertEquals(Style.SUN.asset("cast"), asset)
            jpeg
        })
    }

    @Test fun motionWaitsForRenderedStartAndNeverAnchorsToAnOfflineGuide() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val rendered = File(dir, "start.jpg").apply { writeBytes(jpeg) }
        val previous = sampleFrame(guide).copy(id = "previous", image = "asset:previous.jpg")
        val state = SetState(castImagePath = "cast.jpg", customStylePrompt = "Watercolor", anchorShotId = previous.id,
            board = emptyList(), archivedShots = listOf(previous))
        assertEquals(previous.image, state.continuityAnchorPath())
        val start = sampleFrame(guide)
        val end = start.copy(id = "end", guide = File(dir, "end.png"))
        for (startImage in listOf(rendered.absolutePath, guide.absolutePath)) {
            val calls = mutableListOf<String>()
            FilmProduction.generateMotionFrames(start, end, state, SetState()) { frame, cast, reference ->
                assertEquals("cast.jpg", cast)
                if (frame.id == start.id) {
                    assertEquals(previous.image, reference)
                    yield()
                    calls += frame.id
                    frame.copy(image = startImage)
                } else {
                    assertEquals(listOf(start.id), calls)
                    assertEquals(rendered.absolutePath.takeIf { startImage == it }, reference)
                    assertEquals(reference != null, frame.prompt.contains(CONTINUITY_DIRECTION))
                    assertTrue(frame.prompt.contains("Watercolor"))
                    calls += frame.id
                    frame
                }
            }
            assertEquals(listOf(start.id, end.id), calls)
        }
    }

    @Test fun textOnlyPlanningDisclosesItsUnusedImage() = runBlocking {
        val result = SceneBlueprintClient().build(AiSettings(), "Courtyard", jpeg, Style.RAIN)
        assertTrue(result.source.contains("当前模型未读取参考图"))
        assertTrue(result.source.contains("参考"))
    }
}
