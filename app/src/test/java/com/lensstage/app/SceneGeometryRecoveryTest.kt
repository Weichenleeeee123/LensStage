package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test

class SceneGeometryRecoveryTest {
    private val size = V3(2f,1f,1f)

    @Test fun recoveredCoursesKeepPlannedEnvelopeAndDiscardIncompleteText() {
        val courses = """
            material(.4,.2,.1) { box(1.8,.1,.8) }
            material(.7,.5,.3) { translate(0,.1,0) { box(1.6,.7,.85) } }
            material(.9,.8,.5) { box(2,.1,1) }
        """.trimIndent()
        val raw = courses + "\nmaterial(.2,.2,"
        val candidate = checkNotNull(SceneGeometryRecovery.candidate(raw,size,true))
        val (model, report) = CodeCadEngine.compileGeneratedToModel("分层体",candidate)
        val b = propBounds(Prop(1,model,V3()))
        assertEquals(size.x,b.max.x-b.min.x,.001f)
        assertEquals(size.y,b.max.y,.001f)
        assertEquals(3,report.emissionBounds.size)
        assertEquals(model.parts,CodeCadEngine.compile(model.code).parts)
        assertNull(SceneGeometryRecovery.candidate(raw,size,false))
        assertNull(SceneGeometryRecovery.candidate(raw.replace("0,.1,0","1,.1,0"),size,true))
        assertNull(SceneGeometryRecovery.candidate(raw+"join(",size,true))
        assertNull(SceneGeometryRecovery.candidate(raw,V3(2f,3f,1f),true))
    }

    @Test fun uprightCentresCorrectOnlyForGroundedGroupsAndPassStrictValidation() {
        val raw = """grounded {
            translate(-.5,0,0){ cylinder(.04,1,12) }
            translate(.5,0,0){ cylinder(.04,1,12) }
            translate(0,1,0){ box(1.2,.05,.2) }
        }"""
        assertThrows(CodeCadException::class.java) { CodeCadEngine.compileGeneratedToModel("架",raw) }
        val fixed = checkNotNull(SceneGeometryRecovery.candidate(raw,size,false))
        assertEquals(3,CodeCadEngine.compileGeneratedToModel("架",fixed).second.emissionBounds.size)
        assertNull(SceneGeometryRecovery.candidate(raw.replace("grounded",""),size,false))
    }
}
