package com.lensstage.app

import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.AiTransport
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.MeshPrimitives
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class M7CodeCadTest {
    @Test fun architecturalPrimitivesHaveGroundedFiniteGeometryAndUnitNormals() {
        val scripts = listOf(
            "roof(8, 1.3, .7, flare = .4)", "pillar(.16, 2.1)",
            "arch(2, 2.4, .35, .22)", "stairs(2, 1.8, 3, 12)",
            "wall(5, 3, .3, windowCols = 4, door = true)", "lantern(.16, .32)",
            "gable_roof(3, 1, 2, overhang = .25)"
        )
        for (script in scripts) {
            val report = CodeCadEngine.compile(script)
            assertTrue(script, report.triangleCount > 0)
            assertEquals(script, 0f, report.parts.minOf { part ->
                part.positions.indices.step(3).minOf { part.positions[it + 1] }
            }, 1e-5f)
            for (part in report.parts) {
                assertTrue(script, part.positions.all(Float::isFinite))
                assertTrue(script, part.indices.all { it in 0 until part.positions.size / 3 })
                for (i in part.normals.indices step 3) {
                    val (x, y, z) = Triple(part.normals[i], part.normals[i + 1], part.normals[i + 2])
                    assertEquals(script, 1f, sqrt(x * x + y * y + z * z), 1e-4f)
                }
            }
        }
        val (frame, body) = MeshPrimitives.lantern(.16f, .32f, .15f)
        fun top(positions: FloatArray) = positions.indices.step(3).maxOf { positions[it + 1] }
        assertEquals(0f, top(frame.positions), 1e-5f)
        assertTrue(top(body.positions) < -.15f)
        assertTrue(CodeCadEngine.compile("lantern(.16,.32)").parts.any { it.emissive > .8f })
    }

    @Test fun wallAndArchLeaveOpeningsThroughBothFaces() {
        fun hits(script: String, x: Float, y: Float): Boolean = CodeCadEngine.compile(script).parts.any { part ->
            part.indices.indices.step(3).any { i ->
                fun side(a: Int, b: Int): Float {
                    val first = part.indices[i + a] * 3
                    val second = part.indices[i + b] * 3
                    val p = part.positions
                    return (p[second] - p[first]) * (y - p[first + 1]) -
                        (p[second + 1] - p[first + 1]) * (x - p[first])
                }
                val cross = listOf(side(0, 1), side(1, 2), side(2, 0))
                cross.any { it != 0f } && (cross.all { it >= 0f } || cross.all { it <= 0f })
            }
        }
        val wall = "wall(6,3,.3,2,true)"
        assertFalse(hits(wall, 0f, .6f))
        assertFalse(hits(wall, -2f, 1.8f))
        assertTrue(hits(wall, -2f, .6f))
        val arch = "arch(2,2.4,.35,.22)"
        assertFalse(hits(arch, 0f, 1.9f))
        assertTrue(hits(arch, 0f, 2.3f))
    }

    @Test fun groundedAndStackMoveEachAssemblyAsAUnit() {
        val report = CodeCadEngine.compile("""
            stack(overlap = .03) {
              grounded {
                material(.4,.4,.4)
                translate(0,6,0) { box(3,.4,3) }
              }
              material(.7,.2,.1) {
                radial(4,.8) { translate(0,-7,0) { pillar(.12,1.5) } }
              }
              material(.1,.2,.3) { translate(0,19,0) { roof(4,1,.5) } }
            }
        """.trimIndent())
        fun ys(i: Int) = report.parts[i].positions.filterIndexed { index, _ -> index % 3 == 1 }
        assertEquals(0f, ys(0).min(), 1e-5f)
        assertEquals(ys(0).max() - .03f, ys(1).min(), 1e-5f)
        assertEquals(ys(1).max() - .03f, ys(2).min(), 1e-5f)
    }

    @Test fun detachedFragmentsReportCoordinatesAndFloatingDoesNotBridgeSupport() {
        val base = "grounded { box(2,.4,2) }"
        val cone = "translate(4,2,0) { cone(.3,.6) }"
        val error = assertThrows(CodeCadException::class.java) { CodeCadEngine.compile("$base\n$cone") }
        assertTrue(error.message!!.contains("1 个悬空碎片"))
        assertTrue(error.message!!.contains("(4.00, 2.00, 0.00)"))
        assertTrue(error.message!!.contains("主体包围盒"))
        CodeCadEngine.compile("$base\nfloating { $cone }")
        assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compile("$base\nfloating { translate(0,1,0) { box(1,2,1) } }\ntranslate(0,1.9,0) { box(.5,.3,.5) }")
        }
    }

    @Test fun raisedEaveDoesNotCrossItsUnderside() {
        val roof = MeshPrimitives.roof(8, 1.25f, .42f, .42f, .2f)
        val outer = roof.positions[0]
        val raisedEdge = roof.positions[1]
        for (i in roof.positions.indices step 3) {
            val x = roof.positions[i]
            val z = roof.positions[i + 2]
            // The soffit is the last vertex fan. Sample the top along the same corner ridge.
            if (i < (roof.positions.size - (8 * 8 + 1) * 3) && x in .01f..(outer - .01f) && z == 0f) {
                assertTrue("Roof skin crosses its soffit at radius $x", roof.positions[i + 1] > raisedEdge * x / outer)
            }
        }
    }

    @Test fun onlineCodeCadSendsBothCompilerErrorsAndAllowsArkThinking() = runBlocking {
        var calls = 0
        val client = CodeCadClient(object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("chat/completions", route)
                assertEquals(4096, body.getInt("max_tokens"))
                assertFalse(body.has("thinking"))
                val messages = body.getJSONArray("messages")
                val feedback = messages.getJSONObject(messages.length() - 1).getString("content")
                val response = when (++calls) {
                    1 -> "box(1, )"
                    2 -> {
                        assertTrue(feedback.contains("第 1 行"))
                        "grounded { box(2,.4,2) }\ntranslate(4,2,0) { cone(.3,.6) }"
                    }
                    else -> {
                        assertTrue(feedback.contains("(4.00, 2.00, 0.00)"))
                        assertTrue(feedback.contains("主体包围盒"))
                        "stack { box(2,.4,2); pillar(.12,1.5) }"
                    }
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", response))
                ))
            }

            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected get")
            override suspend fun download(url: String): ByteArray = error("Unexpected download")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected edit")
        })
        val result = client.refine(AiSettings(key = "test-transport"), "立柱", "box(1,1,1)", "加高")
        assertEquals(3, calls)
        assertEquals("在线自修复改模", result.source)
    }
}
