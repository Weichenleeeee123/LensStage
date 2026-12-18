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

    @Test fun salvageTruncatedHeroDropsMicroDetailAndZenoLoopsCleanly() {
        val carPrefix = """
            material(0.16,0.17,0.19){
              translate(0,0.34,0){ box(3.9,0.16,1.62) }
              translate(0,0.46,0){ box(3.7,0.12,1.5) }
            }
            material(0.62,0.64,0.66){
              extrude([[-2.2,0.42],[-1.55,0.86],[-0.55,1.34],[0.55,1.42],[1.62,0.92],[2.2,0.42]],1.72)
            }
            material(0.10,0.11,0.13){
              translate(-0.20,1.38,0){ box(1.50,0.05,1.42) }
            }
            material(0.16,0.17,0.19){
              mirror("x"){ mirror("z"){
                translate(1.42,0.34,0.86){ wheel(0.34,0.22,rim=0.24,spokes=8,axis="z",segs=20) }
              } }
            }
            material(0.72,0.74,0.76){
              translate(2.20,0.62,0.55){ box(0.06,0.14,0.30) }
              translate(-2.20,0.62,-0.55){ box(0.06,0.14,0.30) }
            }
        """.trimIndent()
        val badRodBlock = """
            material(0.10,0.11,0.13){
              translate(-1.62,0.98,0.78){ rod([0,0,0],[0.0,0.0,0.0],0.02) }
            }
        """.trimIndent()
        val carLoop = buildString {
            appendLine(carPrefix)
            appendLine(badRodBlock)
            for (k in 0 until 14) {
                val c = if (k % 2 == 0) "0.72,0.74,0.76" else "0.30,0.32,0.35"
                val y = "%.2f".format(java.util.Locale.ROOT, 0.98 - k * 0.04)
                appendLine("material($c){\n  translate(-1.62,$y,0.78){ box(0.04,0.04,0.04) }\n}")
            }
            append("material(0.30,0.32,")
        }
        val carCandidates = SceneGeometryRecovery.salvageTruncatedHero(carLoop, V3(4.4f, 1.5f, 1.9f))
        assertTrue(carCandidates.isNotEmpty())
        val compiledCar = carCandidates.firstNotNullOfOrNull { src ->
            try {
                CodeCadEngine.compileGeneratedToModel("待修轿车", src)
            } catch (_: CodeCadException) {
                null
            }
        }
        assertNotNull(compiledCar)
        val carBounds = propBounds(Prop(1, compiledCar!!.first, V3()))
        assertTrue((carBounds.max.x - carBounds.min.x) > 4.0f)
        assertTrue((carBounds.max.y - carBounds.min.y) > 1.2f)

        val boatPrefix = """
            material(0.42,0.28,0.16){
              rotate(0,90,0){
                extrude([[-1.80,0.00],[-1.55,0.34],[-0.60,0.58],[0.60,0.60],[1.55,0.40],[1.80,0.00]],1.30)
              }
            }
            material(0.62,0.45,0.28){
              translate(0,0.56,0.00){ box(1.22,0.06,3.30) }
            }
            material(0.48,0.33,0.20){
              translate(0,0.62,-0.55){ box(1.10,0.08,0.34) }
            }
            material(0.48,0.33,0.20){
              translate(0,0.62,0.55){ box(1.10,0.08,0.34) }
            }
            material(0.36,0.24,0.14){
              translate(0,0.66,1.62){ box(0.72,0.06,0.10) }
              translate(0,0.66,-1.62){ box(1.16,0.06,0.10) }
            }
        """.trimIndent()
        val boatZenoLoop = buildString {
            appendLine(boatPrefix)
            var width = 0.86
            for (k in 0 until 20) {
                val y = "%.2f".format(java.util.Locale.ROOT, 0.70 + k * 0.04)
                val w = "%.6f".format(java.util.Locale.ROOT, width)
                appendLine("material(0.30,0.20,0.12){\n  translate(0,$y,0){ box($w,0.03,0.08) }\n}")
                width *= 0.5
            }
            append("material(0.50,0.3")
        }
        val boatCandidates = SceneGeometryRecovery.salvageTruncatedHero(boatZenoLoop, V3(1.5f, 0.75f, 3.6f))
        assertTrue(boatCandidates.isNotEmpty())
        val compiledBoat = boatCandidates.firstNotNullOfOrNull { src ->
            try {
                CodeCadEngine.compileGeneratedToModel("小船", src)
            } catch (_: CodeCadException) {
                null
            }
        }
        assertNotNull(compiledBoat)
        val boatBounds = propBounds(Prop(2, compiledBoat!!.first, V3()))
        assertTrue((boatBounds.max.z - boatBounds.min.z) > 3.2f)
    }
}
