package com.lensstage.app

import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.openingSet
import com.lensstage.app.domain.scopeBarPixels
import com.lensstage.app.render.Shutter
import com.lensstage.app.state.SetState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Wave4GuideMatteTest {
    @Test fun scopeMasksOnlyTopAndBottomAndLeavesTheNext16By9PngByteIdentical() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val state = SetState(props = openingSet, camera = Camera(pitch = -6f, roll = 15f), focal = 35)
        suspend fun render(snapshot: SetState) = Shutter.shoot(context, snapshot, SystemClock.elapsedRealtimeNanos()).file

        val open = render(state)
        val scope = render(state.copy(aspectScope = true))
        val reopened = render(state)
        assertArrayEquals(open.readBytes(), reopened.readBytes())
        val fullImage = checkNotNull(BitmapFactory.decodeFile(open.path))
        val matteImage = checkNotNull(BitmapFactory.decodeFile(scope.path))
        assertEquals(1024, matteImage.width)
        assertEquals(576, matteImage.height)
        val width = matteImage.width
        val height = matteImage.height
        val matte = scopeBarPixels(width, height)
        val actual = IntArray(width * height)
        val expected = IntArray(width * height)
        matteImage.getPixels(actual, 0, width, 0, 0, width, height)
        fullImage.getPixels(expected, 0, width, 0, 0, width, height)
        assertTrue(expected.take(matte * width).any { it != Color.BLACK })
        expected.fill(Color.BLACK, 0, matte * width)
        expected.fill(Color.BLACK, (height - matte) * width, expected.size)
        assertArrayEquals(expected, actual)
    }
}
