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

    @Test fun arkSendsGuideAndPoseMapInDefaultGroupGMode() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val pose = File(dir, "pose.png").apply { writeBytes(png + 2.toByte()) }
        val frame = sampleFrame(guide).copy(poseFile = pose)
        val transport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("images/generations", route)
                val references = body.getJSONArray("image")
                assertEquals(2, references.length())
                assertTrue(references.getString(0).startsWith("data:image/png;base64,"))
                assertTrue(references.getString(1).startsWith("data:image/png;base64,"))
                assertArrayEquals(guide.readBytes(), Base64.getDecoder().decode(references.getString(0).substringAfter(',')))
                assertArrayEquals(pose.readBytes(), Base64.getDecoder().decode(references.getString(1).substringAfter(',')))
                val prompt = body.getString("prompt")
                assertTrue(prompt.contains(POSE_MAP_DIRECTION))
                assertFalse(prompt.contains(CONTINUITY_DIRECTION))
                assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
                return response
            }
        }
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(transport).render(AiSettings(), frame, null, null) { asset ->
                error("Built-in cast asset must not be read: $asset")
            },
        )
    }

    @Test fun arkAndVertexEnforceAtMostTwoImagesWithStrictPrecedence() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val pose = File(dir, "pose.png").apply { writeBytes(png + 2.toByte()) }
        val cast = File(dir, "cast.png").apply { writeBytes(png + 1.toByte()) }
        val emptyCast = File(dir, "empty-cast.png").apply { writeBytes(ByteArray(0)) }
        val anchor = File(dir, "anchor.png").apply { writeBytes(png + 3.toByte()) }
        val withPose = sampleFrame(guide).copy(poseFile = pose)
        val withoutPose = sampleFrame(guide)

        // 1. Continuity + cast + pose -> sends ONLY 2 images (guide + continuity) across Ark JSON, Ark edit, and Vertex.
        val arkContinuityTransport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val references = body.getJSONArray("image")
                assertEquals(2, references.length())
                assertArrayEquals(guide.readBytes(), Base64.getDecoder().decode(references.getString(0).substringAfter(',')))
                assertArrayEquals(anchor.readBytes(), Base64.getDecoder().decode(references.getString(1).substringAfter(',')))
                val prompt = body.getString("prompt")
                assertTrue(prompt.contains(CONTINUITY_DIRECTION))
                assertFalse(prompt.contains(POSE_MAP_DIRECTION))
                assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
                return response
            }

            override suspend fun editImage(
                settings: AiSettings,
                prompt: String,
                guide: ByteArray,
                auxiliary: ByteArray?,
                auxiliaryLabel: String,
            ): JSONObject {
                assertEquals("continuity", auxiliaryLabel)
                assertArrayEquals(anchor.readBytes(), auxiliary)
                val body = ArkTransport.editPayload(
                    "test-boundary", settings.image, prompt, guide, auxiliary, auxiliaryLabel,
                ).toString(Charsets.ISO_8859_1)
                assertEquals(2, Regex("image\\[\\]").findAll(body).count())
                assertTrue(body.contains("filename=\"continuity.png\""))
                assertTrue(body.contains(CONTINUITY_DIRECTION))
                assertFalse(body.contains(POSE_MAP_DIRECTION))
                assertFalse(body.contains(CUSTOM_CAST_DIRECTION))
                return response
            }
        }
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(arkContinuityTransport).render(AiSettings(), withPose, cast.path, anchor.path) { error(it) },
        )
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(arkContinuityTransport).render(AiSettings(edits = true), withPose, cast.path, anchor.path) { error(it) },
        )

        val vertexSettings = AiSettings(mediaProvider = MediaProvider.VERTEX, vertex = VertexMediaSettings(project = "lensstage-test"))
        val vertexContinuity = VertexMediaClient(VertexTransport { _, _, body ->
            val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            assertEquals(3, parts.length())
            val prompt = parts.getJSONObject(0).getString("text")
            assertTrue(prompt.contains(CONTINUITY_DIRECTION))
            assertFalse(prompt.contains(POSE_MAP_DIRECTION))
            assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
            listOf(guide, anchor).forEachIndexed { index, file ->
                val inline = parts.getJSONObject(index + 1).getJSONObject("inlineData")
                assertEquals(mediaImageMime(file.readBytes()), inline.getString("mimeType"))
                assertArrayEquals(file.readBytes(), Base64.getDecoder().decode(inline.getString("data")))
            }
            JSONObject("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"iVBORw=="}}]}}]}""")
        })
        assertArrayEquals(
            png,
            ImageGeneratorClient(vertex = vertexContinuity).render(vertexSettings, withPose, cast.path, anchor.path) { error(it) },
        )

        // 2. Cast + pose (no continuity) -> sends ONLY 2 images (guide + cast) with CUSTOM_CAST_DIRECTION.
        val arkCastTransport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val references = body.getJSONArray("image")
                assertEquals(2, references.length())
                assertArrayEquals(cast.readBytes(), Base64.getDecoder().decode(references.getString(1).substringAfter(',')))
                val prompt = body.getString("prompt")
                assertTrue(prompt.contains(CUSTOM_CAST_DIRECTION))
                assertFalse(prompt.contains(POSE_MAP_DIRECTION))
                assertFalse(prompt.contains(CONTINUITY_DIRECTION))
                return response
            }
        }
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(arkCastTransport).render(AiSettings(), withPose, cast.path, null) { error(it) },
        )
        val vertexCast = VertexMediaClient(VertexTransport { _, _, body ->
            val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            assertEquals(3, parts.length())
            val prompt = parts.getJSONObject(0).getString("text")
            assertTrue(prompt.contains(CUSTOM_CAST_DIRECTION))
            assertFalse(prompt.contains(POSE_MAP_DIRECTION))
            assertArrayEquals(cast.readBytes(), Base64.getDecoder().decode(parts.getJSONObject(2).getJSONObject("inlineData").getString("data")))
            JSONObject("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"iVBORw=="}}]}}]}""")
        })
        assertArrayEquals(
            png,
            ImageGeneratorClient(vertex = vertexCast).render(vertexSettings, withPose, cast.path, null) { error(it) },
        )
        assertFalse(SetState(castImagePath = cast.absolutePath).exposurePrompt(null).contains("Navy trench coat"))

        // 3. 0-byte custom cast + pose -> ignores empty cast and falls back to pose map.
        val emptyCastTransport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val references = body.getJSONArray("image")
                assertEquals(2, references.length())
                assertArrayEquals(pose.readBytes(), Base64.getDecoder().decode(references.getString(1).substringAfter(',')))
                val prompt = body.getString("prompt")
                assertTrue(prompt.contains(POSE_MAP_DIRECTION))
                assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
                return response
            }
        }
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(emptyCastTransport).render(AiSettings(), withPose, emptyCast.path, null) { error(it) },
        )

        // 4. No continuity, cast, or pose (Group C empty location) -> sends ONLY 1 image (guide).
        val singleGuideTransport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val references = body.getJSONArray("image")
                assertEquals(1, references.length())
                assertArrayEquals(guide.readBytes(), Base64.getDecoder().decode(references.getString(0).substringAfter(',')))
                val prompt = body.getString("prompt")
                assertFalse(prompt.contains(POSE_MAP_DIRECTION))
                assertFalse(prompt.contains(CONTINUITY_DIRECTION))
                assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
                return response
            }
        }
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(singleGuideTransport).render(AiSettings(), withoutPose, null, null) { error(it) },
        )
        val vertexSingleGuide = VertexMediaClient(VertexTransport { _, _, body ->
            val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            assertEquals(2, parts.length())
            val prompt = parts.getJSONObject(0).getString("text")
            assertFalse(prompt.contains(POSE_MAP_DIRECTION))
            assertFalse(prompt.contains(CONTINUITY_DIRECTION))
            assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
            assertArrayEquals(guide.readBytes(), Base64.getDecoder().decode(parts.getJSONObject(1).getJSONObject("inlineData").getString("data")))
            JSONObject("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"iVBORw=="}}]}}]}""")
        })
        assertArrayEquals(
            png,
            ImageGeneratorClient(vertex = vertexSingleGuide).render(vertexSettings, withoutPose, null, null) { error(it) },
        )
    }

    @Test fun explicitlySelectedBuiltInCastUsesTextDirectionWithoutSendingCastImage() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val pose = File(dir, "pose.png").apply { writeBytes(png + 2.toByte()) }
        val scene = SetState(style = Style.RAIN, builtInCastStyle = Style.SUN)
        val prompt = scene.exposurePrompt("asset:missing.jpg")
        assertTrue(prompt.contains(Style.SUN.direction))

        val singleTransport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals(1, body.getJSONArray("image").length())
                val sentPrompt = body.getString("prompt")
                assertFalse(sentPrompt.contains(CONTINUITY_DIRECTION))
                assertFalse(sentPrompt.contains(POSE_MAP_DIRECTION))
                return response
            }
        }
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(singleTransport).render(
                AiSettings(), sampleFrame(guide).copy(prompt = prompt), null, "asset:missing.jpg", scene.builtInCastStyle,
            ) { asset ->
                if (asset == "missing.jpg") throw java.io.FileNotFoundException(asset)
                error("Built-in cast asset must not be read: $asset")
            },
        )

        val poseTransport = object : Transport() {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val images = body.getJSONArray("image")
                assertEquals(2, images.length())
                assertArrayEquals(pose.readBytes(), Base64.getDecoder().decode(images.getString(1).substringAfter(',')))
                val sentPrompt = body.getString("prompt")
                assertTrue(sentPrompt.contains(POSE_MAP_DIRECTION))
                assertFalse(sentPrompt.contains(CONTINUITY_DIRECTION))
                assertFalse(sentPrompt.contains(CUSTOM_CAST_DIRECTION))
                return response
            }
        }
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            ImageGeneratorClient(poseTransport).render(
                AiSettings(), sampleFrame(guide).copy(prompt = prompt, poseFile = pose),
                null, "asset:missing.jpg", scene.builtInCastStyle,
            ) { asset ->
                if (asset == "missing.jpg") throw java.io.FileNotFoundException(asset)
                error("Built-in cast asset must not be read: $asset")
            },
        )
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

    @Test fun vertexRetriesTransient429WhileTrialAndNon429FailImmediately() = runBlocking {
        val dir = fixture()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val frame = sampleFrame(guide)

        // 1. VERTEX and VERTEX_PROXY retry HTTP 429 up to 3 attempts total and succeed on attempt 3
        for (provider in listOf(MediaProvider.VERTEX, MediaProvider.VERTEX_PROXY)) {
            var attempts = 0
            val vertex = VertexMediaClient(VertexTransport { _, _, _ ->
                attempts++
                if (attempts < 3) throw IllegalStateException("HTTP 429")
                JSONObject("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"iVBORw=="}}]}}]}""")
            })
            val settings = AiSettings(
                mediaProvider = provider,
                vertex = VertexMediaSettings(project = "lensstage-test", accessToken = "tok"),
                vertexProxy = VertexProxySettings("https://proxy.example", "k".repeat(40)),
            )
            val result = ImageGeneratorClient(vertex = vertex, retryDelayMs = { 0L }).render(settings, frame, null, null) { error(it) }
            assertEquals(3, attempts)
            assertArrayEquals(png, result)
        }

        // 2. TRIAL must NOT retry HTTP 429 (quota/burst)
        var trialAttempts = 0
        val trialVertex = VertexMediaClient(
            transport = VertexTransport { _, _, _ -> error("unused") },
            trialTransport = { _, _, _ ->
                trialAttempts++
                throw IllegalStateException("HTTP 429")
            },
        )
        val trialSettings = AiSettings(
            mediaProvider = MediaProvider.TRIAL,
            trialBase = "https://trial.example",
            trialClientId = "device-12345678",
        )
        val trialErr = runCatching {
            ImageGeneratorClient(vertex = trialVertex, retryDelayMs = { 0L }).render(trialSettings, frame, null, null) { error(it) }
        }.exceptionOrNull()
        assertEquals("HTTP 429", trialErr?.message)
        assertEquals(1, trialAttempts)

        // 3. Non-429 error on VERTEX must NOT retry
        var authAttempts = 0
        val authVertex = VertexMediaClient(VertexTransport { _, _, _ ->
            authAttempts++
            throw IllegalStateException("HTTP 401")
        })
        val vertexSettings = AiSettings(
            mediaProvider = MediaProvider.VERTEX,
            vertex = VertexMediaSettings(project = "lensstage-test", accessToken = "tok"),
        )
        val authErr = runCatching {
            ImageGeneratorClient(vertex = authVertex, retryDelayMs = { 0L }).render(vertexSettings, frame, null, null) { error(it) }
        }.exceptionOrNull()
        assertEquals("HTTP 401", authErr?.message)
        assertEquals(1, authAttempts)
    }
}
