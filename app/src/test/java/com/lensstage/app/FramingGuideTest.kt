package com.lensstage.app

import com.lensstage.app.domain.FramingMode.*
import com.lensstage.app.ui.framingHint
import com.lensstage.app.ui.framingLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingGuideTest {
    @Test fun firstHandheldShotPromptsReleaseAndLeavesLockedStatus() {
        assertTrue(FOLLOW.framingHint(false)!!.contains("右手侧键"))
        assertTrue(HANDHELD.framingHint(false)!!.contains("扣扳机"))
        assertTrue(HANDHELD.framingHint(true)!!.contains("松开侧键"))
        assertNull(LOCKED.framingHint(true))
        assertEquals("定格", LOCKED.framingLabel)
    }

    @Test fun earlyReleaseInvitesAnotherGrip() {
        assertTrue(LOCKED.framingHint(false)!!.contains("再握侧键"))
        assertEquals("手持取景", HANDHELD.framingLabel)
        assertEquals("跟身取景", FOLLOW.framingLabel)
    }
}
