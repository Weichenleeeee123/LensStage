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
class OpenStageShutterTest {
    @Test fun customGeometrySurvivesPlanningAndChangesTheExposedFrame(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        var requests = 0
        // Only the two model replies are fixtures. Exercise the real compiler, framing and EGL.
        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val content = when (++requests) {
                    1 -> """{"stage_shell":{"type":"open"},"props":[],
                        "hero":{"title":"回声装置","brief":"圆盘底座上高低错落的九根音柱","max_width":6},
                        "camera_preset":{"position":[0,2.7,6],"focal":35}}"""
                    2 -> """
                        material(.24,.24,.25)
                        cylinder(2.6,2.55,.24,32)
                        for (i in -4..4) {
                          let h = 3 - abs(i)*.43
                          translate(i*.54,.12+h/2,0) {
                            material(.72,.71,.69)
                            cylinder(.19,.19,h,16)
                          }
                        }
                    """.trimIndent()
                    else -> error("Unexpected request")
                }
                return JSONObject().put("choices", JSONArray().put(JSONObject().put(
                    "message", JSONObject().put("content", content))))
            }
        }
        val scene = SceneBlueprintClient(transport).build(ctx, AiSettings(key = "fixture"), "回声装置", null, Style.SUN)
        val hero = scene.props.single { it.lamp == null }
        assertEquals(BuildRole.HERO, hero.buildRole)
        assertEquals(2, requests)
        val framing = requireNotNull(scene.camera)
        val state = SetState(props = scene.props, camera = framing.camera, focal = framing.focal)
        suspend fun expose(s: SetState): IntArray {
            val image = Shutter.shoot(ctx, s, SystemClock.elapsedRealtimeNanos())
            val bmp = checkNotNull(BitmapFactory.decodeFile(image.file.path))
            return IntArray(bmp.width * bmp.height).also {
                bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                bmp.recycle()
            }
        }
        val full = expose(state)
        val bare = expose(state.copy(props = scene.props.filter { it.lamp != null }))
        assertEquals(1024 * 576, full.size)
        assertTrue("Custom mesh absent from the guide", full.indices.count { full[it] != bare[it] } > full.size / 50)
    }
}
