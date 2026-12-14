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
