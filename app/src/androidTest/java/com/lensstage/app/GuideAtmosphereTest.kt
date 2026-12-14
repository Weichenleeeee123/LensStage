package com.lensstage.app

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.domain.*
import com.lensstage.app.render.Shutter
import com.lensstage.app.state.SetState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideAtmosphereTest {
    @Test fun presetShotsKeepVisibleEnvironment() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (style in Style.entries) {
            val plan = com.lensstage.app.ai.OfflineFilmSets.build(style)
            val camera = requireNotNull(plan.camera)
            val state = SetState(props = plan.props, style = style, camera = camera.camera, focal = camera.focal)
            val guide = Shutter.shoot(context, state, SystemClock.elapsedRealtimeNanos())
            android.util.Log.i("LensStagePreset", "${style.folder}=${guide.file.name}")
            val image = requireNotNull(BitmapFactory.decodeFile(guide.file.path))
            val colors = IntArray(image.width * image.height)
            image.getPixels(colors, 0, image.width, 0, 0, image.width, image.height)
            image.recycle()
            val nearBlack = colors.count { (it and 255) < 14 && (it shr 8 and 255) < 14 && (it shr 16 and 255) < 14 }
            assertTrue("Missing sky or ground in $style", nearBlack < colors.size / 8)
        }
    }

    @Test fun changingStyleRestoresSkyAndFloorAndInvisibleFixturesLeaveNoSilhouette() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        suspend fun pixels(state: SetState): IntArray {
            val shot = Shutter.shoot(context, state, SystemClock.elapsedRealtimeNanos())
            val b = requireNotNull(BitmapFactory.decodeFile(shot.file.path))
            return IntArray(b.width * b.height).also {
                b.getPixels(it, 0, b.width, 0, 0, b.width, b.height)
                b.recycle()
            }
        }
        val sun = SetState(style = Style.SUN, camera = Camera(V3(0f, 1.6f, 3f), 0f, 0f))
        val bright = pixels(sun)
        val night = pixels(sun.copy(style = Style.RAIN))
        val top = bright.size / 3
        assertTrue((0 until top).count { bright[it] != night[it] } > top / 2)
        assertTrue((2 * top until bright.size).count { bright[it] != night[it] } > top / 2)
        val fixture = stock(1, Asset.AMBER, V3(0f, 1.6f, 1f)).copy(lamp = Lamp(Gel.WARM, 0f))
        assertArrayEquals(bright, pixels(sun.copy(props = listOf(fixture))))
    }
}
