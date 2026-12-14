package com.lensstage.app

import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.domain.*
import com.lensstage.app.state.SetState
import com.lensstage.app.state.exposurePrompt
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StoryboardPromptTest {
    @Test fun presetPromptsIncludeCastLockBoundsGenderWardrobeAndPoseMapDirective() {
        for (style in Style.entries) {
            val scene = OfflineFilmSets.build(style)
            val state = SetState(
                props = scene.props,
                camera = checkNotNull(scene.camera).camera,
                focal = scene.camera.focal,
                style = style,
                script = OfflineFilmSets.title(style),
            )
            val prompt = state.exposurePrompt(null)
            assertTrue(prompt.contains("CAST LOCK. Exactly three adult performers total."))
            assertTrue(prompt.contains("visible bounds x="))
            assertTrue(prompt.contains(POSE_MAP_DIRECTION))
            assertFalse(prompt.contains("Image 3"))
            assertFalse(prompt.contains(CONTINUITY_DIRECTION))
            assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
        }
        assertTrue(Style.RAIN.direction.contains("woman"))
        assertTrue(Style.NEON.direction.contains("man in green knit shirt"))
        assertTrue(Style.NEON.direction.contains("woman in scarlet dress"))
        assertTrue(Style.SUN.direction.contains("female courier"))
    }

    @Test fun emptySetFallsBackToGroupCEmptyCastLockAndNoImage2Directive() {
        val state = SetState(props = emptyList(), style = Style.RAIN, script = "空景雨夜")
        val prompt = state.exposurePrompt(null)
        assertTrue(prompt.contains("CAST LOCK. Empty location shot with no people"))
        assertFalse(prompt.contains(POSE_MAP_DIRECTION))
        assertFalse(prompt.contains(CONTINUITY_DIRECTION))
        assertFalse(prompt.contains(CUSTOM_CAST_DIRECTION))
        assertFalse(prompt.contains("Image 2"))
        assertFalse(prompt.contains("Image 3"))
    }

    @Test fun withAuxiliaryReferenceIsIdempotentAndMutuallyExclusive() {
        val base = filmPrompt(OfflineFilmSets.build(Style.SUN).props, Camera(), 24, Style.SUN, "山城")
        val withPose = base.withAuxiliaryReference(AuxReferenceMode.POSE_MAP)
        assertTrue(withPose.contains(POSE_MAP_DIRECTION))
        assertEquals(withPose, withPose.withAuxiliaryReference(AuxReferenceMode.POSE_MAP))

        val switchedToContinuity = withPose.withAuxiliaryReference(AuxReferenceMode.CONTINUITY)
        assertTrue(switchedToContinuity.contains(CONTINUITY_DIRECTION))
        assertFalse(switchedToContinuity.contains(POSE_MAP_DIRECTION))
        assertFalse(switchedToContinuity.contains(CUSTOM_CAST_DIRECTION))

        val switchedToCast = switchedToContinuity.withAuxiliaryReference(AuxReferenceMode.CUSTOM_CAST)
        assertTrue(switchedToCast.contains(CUSTOM_CAST_DIRECTION))
        assertFalse(switchedToCast.contains(CONTINUITY_DIRECTION))
        assertFalse(switchedToCast.contains(POSE_MAP_DIRECTION))

        val cleared = switchedToCast.withAuxiliaryReference(AuxReferenceMode.NONE)
        assertFalse(cleared.contains(CUSTOM_CAST_DIRECTION))
        assertFalse(cleared.contains(CONTINUITY_DIRECTION))
        assertFalse(cleared.contains(POSE_MAP_DIRECTION))
    }

    @Test fun customCastAndContinuityModesFollowStrictPrecedence() {
        val dir = Files.createTempDirectory("storyboard-prompt-test").toFile()
        val castFile = File(dir, "cast.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val scene = OfflineFilmSets.build(Style.SUN)
        val state = SetState(
            props = scene.props,
            camera = checkNotNull(scene.camera).camera,
            focal = 24,
            style = Style.SUN,
            castImagePath = castFile.absolutePath,
        )
        val customPrompt = state.exposurePrompt(null)
        assertTrue(customPrompt.contains(CUSTOM_CAST_DIRECTION))
        assertFalse(customPrompt.contains(POSE_MAP_DIRECTION))

        val anchoredPrompt = state.exposurePrompt("anchor.png")
        assertTrue(anchoredPrompt.contains(CONTINUITY_DIRECTION))
        assertFalse(anchoredPrompt.contains(CUSTOM_CAST_DIRECTION))
        assertFalse(anchoredPrompt.contains(POSE_MAP_DIRECTION))
    }
}
