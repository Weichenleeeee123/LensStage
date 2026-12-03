package com.lensstage.app

import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.domain.*
import com.lensstage.app.render.ProceduralBlueprint
import com.lensstage.app.state.FilmProduction
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class M2CoreUnitTest {
    @Test fun verticalFovMatches36mm16by9SensorAndDecreasesWithFocalLength() {
        val fov24 = verticalFov(24)
        val fov50 = verticalFov(50)
        val fov85 = verticalFov(85)
        assertEquals(45.75f, fov24, 0.05f)
        assertEquals(22.90f, fov50, 0.05f)
        assertEquals(13.59f, fov85, 0.05f)
        assertTrue(fov24 > fov50 && fov50 > fov85)
    }

    @Test fun filmPromptReflectsKeyLightSidePitchFramingAndLens() {
        val leftKey = stock(1, Asset.AMBER, V3(-2.0f, 2.35f, 0f), 0f)
        val rightWeak = stock(2, Asset.CYAN, V3(2.0f, 1.80f, 0f), 0f)
        val promptLeftLow = filmPrompt(
            listOf(rightWeak, leftKey),
            Camera(V3(0f, 1.43f, 4.2f), yaw = 0f, pitch = 12f),
            85, Style.RAIN, "雨夜巷口对峙"
        )
        assertTrue(promptLeftLow.contains("Key light camera-left, 暖琥珀, 8500 lm"))
        assertTrue(promptLeftLow.contains("Low-angle framing, looking up."))
        assertTrue(promptLeftLow.contains("Lens 85 mm"))
        assertTrue(promptLeftLow.contains(Style.RAIN.direction))

        val rotatedRightHigh = filmPrompt(
            listOf(stock(1, Asset.SOFT, V3(-2.0f, 2.0f, 4.2f), 0f)),
            Camera(V3(0f, 1.43f, 4.2f), yaw = 90f, pitch = -14f),
            24, Style.NEON, "霓虹餐厅"
        )
        // With yaw=90 (camera facing -X), a light at (-2, 2, 4.2) is ahead of the camera and to the right.
        // Check exact formula: (p.x - cam.x)*cos(90) - (p.z - cam.z)*sin(90) = 0 - 0 = 0 -> right.
        // Put light at z = 6.2 -> (4.2 - 6.2)*(-1) or (6.2 - 4.2): (p.z - cam.z)=+2 -> -2*sin(90) = -2 -> left!
        assertTrue(rotatedRightHigh.contains("Key light camera-right"))
        assertTrue(rotatedRightHigh.contains("High-angle framing, looking down."))

        val levelAmbient = filmPrompt(
            listOf(stock(1, Asset.ARCH, V3(0f, 0f, 0f), 0f)),
            Camera(V3(0f, 1.43f, 4.2f), yaw = 0f, pitch = 4f),
            50, Style.SUN, "暖阳"
        )
        assertTrue(levelAmbient.contains("Soft ambient light."))
        assertTrue(levelAmbient.contains("Level framing."))
    }

    @Test fun proceduralBlueprintDecodesHierarchyAndRejectsInvalidTrees() {
        val validJson = """
            {
              "name": "阶梯台",
              "root": {
                "type": "group",
                "children": [
                  { "type": "box", "size": [1.15, 0.14, 0.84], "position": [0, 0.07, 0], "shade": 0.65 },
                  { "type": "cylinder", "position": [0, 0.3, 0] }
                ]
              }
            }
        """.trimIndent()
        val bp = ProceduralBlueprint.decode(validJson)
        assertEquals("阶梯台", bp.title)
        assertEquals(Solid.GROUP, bp.root.shape)
        assertEquals(2, bp.root.children.size)
        assertEquals(Solid.BOX, bp.root.children[0].shape)
        assertEquals(0.65f, bp.root.children[0].shade, 0.001f)
        assertEquals(V3(1f, 1f, 1f), bp.root.children[1].size)
        assertEquals(0.82f, bp.root.children[1].shade, 0.001f)

        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"box","size":[0,1,1]}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"box","shade":1.5}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"bad","root":{"type":"pyramid"}}""")
        }

        // Depth > 12 rejected
        var deep = """{"type":"box"}"""
        repeat(14) { deep = """{"type":"group","children":[$deep]}""" }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"too-deep","root":$deep}""")
        }

        // Node budget > 256 rejected
        val children = (1..260).joinToString(",") { """{"type":"box"}""" }
        assertThrows(IllegalArgumentException::class.java) {
            ProceduralBlueprint.decode("""{"name":"too-many","root":{"type":"group","children":[$children]}}""")
        }
    }

    @Test fun sceneBlueprintClientStripsFencesAndSkipsInvalidAssets() {
        val client = SceneBlueprintClient()
        val wrapped = """
            ```json
            {
              "props": [
                { "asset": "standoff", "position": [-0.5, 0, 0.2], "rotation": [0, 30, 0] },
                { "asset": "nonexistent_actor", "position": [0, 0, 0] },
                { "asset": "amber", "position": [-2, 2.2, 1.4], "gel": "WARM", "intensity": 9000 },
                { "blueprint": { "name": "石墩", "root": { "type": "box", "size": [0.5, 0.5, 0.5] } }, "position": [1, 0.25, 0] },
                { "asset": "arch", "position": [0, 0, -1], "scale": 99.0 }
              ]
            }
            ```
        """.trimIndent()
        val props = client.decode(wrapped)
        assertEquals(3, props.size)
        assertEquals(listOf(0, 1, 2), props.map { it.id })
        assertEquals(Model.Stock(Asset.STANDOFF), props[0].model)
        assertEquals(9000f, props[1].lamp!!.intensity, 0.01f)
        assertTrue(props[2].model is Model.Blueprint)

        assertThrows(IllegalArgumentException::class.java) {
            client.decode("""{"props":[{"asset":"unknown_asset"}]}""")
        }
    }

    @Test fun allocateShotNumberIsThreadSafeAndMonotonic() {
        FilmProduction.resetShotSequenceForTest(0)
        val existing = listOf(
            Still("a", 3, 24, Style.RAIN, "s", Camera(), "p", File("g.png"), 10.0)
        )
        val threads = 16
        val perThread = 25
        val latch = CountDownLatch(1)
        val results = ConcurrentHashMap.newKeySet<Int>()
        val workers = (1..threads).map {
            thread {
                latch.await()
                repeat(perThread) {
                    results.add(FilmProduction.allocateShotNumber(existing))
                }
            }
        }
        latch.countDown()
        workers.forEach { it.join() }
        assertEquals(threads * perThread, results.size)
        assertEquals(4, results.min())
        assertEquals(3 + threads * perThread, results.max())
        FilmProduction.resetShotSequenceForTest(0)
    }
}
