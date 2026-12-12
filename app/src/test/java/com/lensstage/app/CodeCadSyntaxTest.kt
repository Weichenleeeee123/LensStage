package com.lensstage.app

import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.MeshBudget
import org.junit.Assert.*
import org.junit.Test

class CodeCadSyntaxTest {
    @Test fun newScriptsRequireExplicitSegmentCountsButSavedFrustaKeepTheirOriginalDimensions() {
        val source = "let column_r=.125; let column_h=1.3\ncylinder(column_r,column_h,12)"
        val legacy = CodeCadEngine.compileToModel("old", source).second
        assertEquals(12f, legacy.emissionBounds.single().max.y, 1e-5f)
        assertEquals(CodeCadEngine.compile("cylinder(.125,1.3,12,24)").parts, legacy.parts)
        val error = assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compileGeneratedToModel("new", source)
        }
        assertEquals(2, error.line)
        assertTrue(error.message.orEmpty().contains("cylinder(r,r,h,segs)"))
        assertTrue(error.message.orEmpty().contains("cylinder(rb,rt,h,segs)"))
        val fixed = CodeCadEngine.compileGeneratedToModel("new", "cylinder(.125,.125,1.3,12)").second
        assertEquals(1.3f, fixed.emissionBounds.single().max.y, 1e-5f)
        val taper = "cylinder(.2,.1,1.6,24)"
        assertEquals(CodeCadEngine.compile("cylinder(.2,.1,1.6)").parts,
            CodeCadEngine.compileGeneratedToModel("new", taper).second.parts)
        assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compileGeneratedToModel("new", "cylinder(.2,1.4)", MeshBudget(10, 10))
        }
    }

    @Test fun misplacedTransformsOnSolidsNeverDisappearSilently() {
        val solids = listOf(
            "box", "sphere", "cylinder", "cone", "torus", "tube", "lathe", "extrude",
            "pillar", "roof", "gable_roof", "lantern", "arch", "stairs", "wall", "panel", "beam"
        )
        for (solid in solids) {
            val error = assertThrows(CodeCadException::class.java) {
                CodeCadEngine.compile("material(.5,.5,.5)\n$solid(2.5,.3) { translate(0,.15,0) }")
            }
            assertEquals(2, error.line)
            assertTrue(error.message.orEmpty().contains("translate(x,y,z) { $solid(...) }"))
        }
        val source = "material(.5,.5,.5) { translate(2,.15,0) { cylinder(2.5,.3) } }"
        assertEquals(2f, CodeCadEngine.compileGeneratedToModel("base", source).second
            .emissionBounds.single().center.x, 1e-5f)
    }
}
