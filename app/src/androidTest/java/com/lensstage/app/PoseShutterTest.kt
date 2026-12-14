package com.lensstage.app

import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.domain.Style
import com.lensstage.app.render.Shutter
import com.lensstage.app.state.SetState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PoseShutterTest {
    @Test fun presetShootProducesDepthOccludedPoseMapAndNormalizedBounds(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sun = OfflineFilmSets.build(Style.SUN)
        val framing = checkNotNull(sun.camera)
        val state = SetState(props = sun.props, camera = framing.camera, focal = framing.focal, style = Style.SUN)
        val guide = Shutter.shoot(context, state, SystemClock.elapsedRealtimeNanos())
        assertTrue(guide.file.isFile)
        val poseFile = checkNotNull(guide.poseFile)
        assertTrue(poseFile.isFile)
        val blocking = checkNotNull(guide.blocking)
        assertEquals(3, blocking.actors.size)
        for (actor in blocking.actors) {
            assertTrue(actor.bounds.minX in 0f..100f)
            assertTrue(actor.bounds.maxX in 0f..100f)
            assertTrue(actor.bounds.minX < actor.bounds.maxX)
            assertTrue(actor.bounds.minY in 0f..100f)
            assertTrue(actor.bounds.maxY in 0f..100f)
            assertTrue(actor.bounds.minY < actor.bounds.maxY)
        }
        val bmp = checkNotNull(BitmapFactory.decodeFile(poseFile.path))
        try {
            assertEquals(1024, bmp.width)
            assertEquals(576, bmp.height)
            assertEquals(Color.BLACK, bmp.getPixel(0, 0))
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            assertTrue(pixels.count { it != Color.BLACK } > 200)
        } finally {
            bmp.recycle()
        }
    }
}
