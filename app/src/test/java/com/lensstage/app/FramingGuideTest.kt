package com.lensstage.app

import com.lensstage.app.domain.FramingMode.*
import com.lensstage.app.ui.framingHint
import com.lensstage.app.ui.framingLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingGuideTest {
    @Test fun followAndLockedExposeClearStatusAndHints() {
        assertTrue(FOLLOW.framingHint().contains("左摇杆"))
        assertTrue(LOCKED.framingHint().contains("恢复跟身"))
        assertEquals("跟身取景", FOLLOW.framingLabel)
        assertEquals("定格", LOCKED.framingLabel)
    }
}
