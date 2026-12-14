package com.lensstage.app

import com.lensstage.app.ui.shotStatus
import com.lensstage.app.state.SetState
import com.lensstage.app.state.exposurePrompt
import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test

class ShotFeedbackTest {
    @Test fun localGuideCannotPassForGeneratedStill() {
        assertEquals("重绘失败", shotStatus("离线实拍 · HTTP 429", true))
        assertEquals("生成失败", shotStatus("离线实拍 · HTTP 429", false))
        assertEquals("白模", shotStatus("白模草稿", false))
        assertEquals("生成中", shotStatus("生成中", false))
        assertEquals("AI 剧照", shotStatus("在线生成", true))
    }
    @Test fun defaultIsLiveActionWithOptionalArtDirection() {
        val prompt = filmPrompt(emptyList(), Camera(), 35, Style.SUN, "")
        assertTrue(prompt.contains("photorealistic live-action"))
        assertTrue(prompt.contains("blocking model"))
        assertFalse(prompt.contains("cel animation"))
        for (style in Style.entries) {
            val cast = SetState(builtInCastStyle = style).exposurePrompt(null)
            assertTrue(cast.contains("photorealistic live-action"))
            assertTrue(cast.contains(style.direction))
        }
        assertFalse(filmPrompt(emptyList(), Camera(), 35, Style.SUN, "", customStylePrompt = "watercolor").contains("photorealistic live-action"))
    }
}
