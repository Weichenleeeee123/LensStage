package com.lensstage.app

import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.ai.VideoGeneratorClient
import com.lensstage.app.ai.VideoTaskStatus
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.Solid
import com.lensstage.app.domain.V3
import com.lensstage.app.render.ProceduralBlueprint
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class M4BCoreUnitTest {
    private fun collectPrimitives(root: com.lensstage.app.domain.Primitive): List<com.lensstage.app.domain.Primitive> =
        listOf(root) + root.children.flatMap { collectPrimitives(it) }

    @Test fun proceduralBlueprintExpandsAllSixArchitecturalMacrosAndMaterials() {
        val stairs = ProceduralBlueprint.decode(
            """{"name":"S","root":{"type":"stairs","steps":5,"size":[1.5,0.75,1.2],"color":[0.8,0.78,0.72]}}"""
        )
        assertEquals(Solid.GROUP, stairs.root.shape)
        assertEquals(5, stairs.root.children.size)
        assertEquals(V3(0.8f, 0.78f, 0.72f), stairs.root.children[0].color)

        val railing = ProceduralBlueprint.decode(
            """{"name":"R","root":{"type":"railing","posts":6,"size":[2.2,1.0,0.08]}}"""
        )
        assertEquals(9, railing.root.children.size) // top rail + mid rail + curb + 6 posts

        val neon = ProceduralBlueprint.decode(
            """{"name":"N","root":{"type":"neon_sign","size":[0.9,0.5,0.12],"color":[0.2,0.85,0.95],"emissive":0.9}}"""
        )
        val neonParts = collectPrimitives(neon.root)
        assertTrue(neonParts.any { it.emissive >= 0.85f && it.color == V3(0.2f, 0.85f, 0.95f) })
        assertTrue(neonParts.any { it.emissive == 0f }) // outer frame rails remain unlit

        val archway = ProceduralBlueprint.decode(
            """{"name":"A","root":{"type":"archway","size":[1.8,2.3,0.32],"thickness":0.24}}"""
        )
        assertEquals(8, archway.root.children.size)

        val booth = ProceduralBlueprint.decode(
            """{"name":"B","root":{"type":"booth","size":[1.65,1.05,1.55],"color":[0.6,0.22,0.2]}}"""
        )
        val boothParts = collectPrimitives(booth.root)
        assertEquals(9, booth.root.children.size)
        assertTrue(boothParts.any { it.shape == Solid.CYLINDER }) // table pedestal

        val lantern = ProceduralBlueprint.decode(
            """{"name":"L","root":{"type":"lantern_post","size":[0.48,2.35,0.48],"color":[1.0,0.76,0.38],"emissive":0.88}}"""
        )
        val lanternParts = collectPrimitives(lantern.root)
        assertTrue(lanternParts.any { it.shape == Solid.SPHERE && it.emissive >= 0.85f })
        assertTrue(lanternParts.any { it.shape == Solid.CONE })
    }

    @Test fun proceduralBlueprintRejectsInvalidMacroAndMaterialValues() {
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"stairs","steps":1}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"railing","posts":20}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"archway","size":[1.0,2.0,0.3],"thickness":0.9}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"box","color":[1.2,0.5,0.5]}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"box","emissive":1.5}}""")
        }
    }

    @Test fun threeOfflineBlueprintsDecodeAndAreDistinctlyDifferentiated() {
        val candidates = listOf(
            File("app/src/main/assets/blueprints"),
            File("src/main/assets/blueprints")
        )
        val assetDir = candidates.first { it.isDirectory }
        val client = SceneBlueprintClient()

        val rainProps = client.decode(File(assetDir, "rain.json").readText())
        val neonProps = client.decode(File(assetDir, "neon.json").readText())
        val sunProps = client.decode(File(assetDir, "sun.json").readText())

        assertEquals(3, rainProps.count { it.lamp != null })
        assertEquals(3, neonProps.count { it.lamp != null })
        assertEquals(3, sunProps.count { it.lamp != null })

        fun blueprintTitles(props: List<com.lensstage.app.domain.Prop>): Set<String> =
            props.mapNotNull { (it.model as? Model.Blueprint)?.title }.toSet()

        val rainTitles = blueprintTitles(rainProps)
        val neonTitles = blueprintTitles(neonProps)
        val sunTitles = blueprintTitles(sunProps)

        assertTrue(rainTitles.size >= 3)
        assertTrue(neonTitles.size >= 3)
        assertTrue(sunTitles.size >= 3)
        assertTrue((rainTitles intersect neonTitles).isEmpty())
        assertTrue((rainTitles intersect sunTitles).isEmpty())
        assertTrue((neonTitles intersect sunTitles).isEmpty())

        fun hasEmissive(props: List<com.lensstage.app.domain.Prop>) =
            props.mapNotNull { (it.model as? Model.Blueprint)?.root }.flatMap { collectPrimitives(it) }.any { it.emissive > 0.5f }

        assertTrue(hasEmissive(rainProps))
        assertTrue(hasEmissive(neonProps))
        assertTrue(hasEmissive(sunProps))
    }

    @Test fun seedancePayloadAndTaskStatusParsingWorkForSingleAndFirstLastFrame() {
        val settings = AiSettings(key = "dummy-key")
        assertEquals("doubao-seedance-2-5-260628", settings.video)
        assertThrows(IllegalArgumentException::class.java) {
            AiSettings(video = "   ")
        }

        val single = VideoGeneratorClient.buildCreatePayload(
            settings = settings,
            prompt = "雨夜推镜 24mm",
            firstFrameDataUri = "data:image/jpeg;base64,AAA",
            lastFrameDataUri = null
        )
        assertEquals("doubao-seedance-2-5-260628", single.getString("model"))
        assertEquals(5, single.getInt("duration"))
        assertEquals("720p", single.getString("resolution"))
        assertEquals("adaptive", single.getString("ratio"))
        assertEquals(2, single.getJSONArray("content").length())
        assertEquals("first_frame", single.getJSONArray("content").getJSONObject(1).getString("role"))

        val paired = VideoGeneratorClient.buildCreatePayload(
            settings = settings,
            prompt = "霓虹环绕",
            firstFrameDataUri = "data:image/jpeg;base64,AAA",
            lastFrameDataUri = "data:image/jpeg;base64,BBB"
        )
        assertEquals(3, paired.getJSONArray("content").length())
        assertEquals("last_frame", paired.getJSONArray("content").getJSONObject(2).getString("role"))

        assertEquals(VideoTaskStatus.Pending, VideoGeneratorClient.parseTaskStatus(JSONObject("""{"status":"running"}""")))
        assertEquals(
            VideoTaskStatus.Succeeded("https://cdn.example/clip.mp4"),
            VideoGeneratorClient.parseTaskStatus(
                JSONObject("""{"status":"succeeded","content":{"video_url":"https://cdn.example/clip.mp4"}}""")
            )
        )
        val failed = VideoGeneratorClient.parseTaskStatus(
            JSONObject("""{"status":"failed","error":{"message":"Quota exceeded"}}""")
        )
        assertTrue(failed is VideoTaskStatus.Failed && failed.reason == "Quota exceeded")
    }
}
