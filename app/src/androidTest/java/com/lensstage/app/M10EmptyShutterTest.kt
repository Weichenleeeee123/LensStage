package com.lensstage.app

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.render.Shutter
import com.lensstage.app.state.SetState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class M10EmptyShutterTest {
    @Test fun planBRendersTheEmptyStageWithoutASelectedProp() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val state = SetState()
        val guide = Shutter.shoot(context, state, SystemClock.elapsedRealtimeNanos())
        assertTrue(guide.file.isFile)
        assertNull(guide.poseFile)
        assertTrue(guide.blocking?.actors?.isEmpty() == true)
        val image = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(guide.file.path, image)
        assertEquals(1024, image.outWidth)
        assertEquals(576, image.outHeight)
    }
}
