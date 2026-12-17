package com.lensstage.app

import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.MeshBudget
import org.junit.Assert.*
import org.junit.Test

class CodeCadSyntaxTest {
    @Test fun compactDeclarationsRespectScopeAndArrayCommas() {
        val report = CodeCadEngine.compile("let a=1,b=a*2; translate(0,0,0){ let p=[a,b],c=p[1]+1; box(a,b,c) }")
        val b = report.emissionBounds.single()
        assertEquals(2f,b.max.y,.001f)
        assertEquals(3f,b.max.z-b.min.z,.001f)
        assertThrows(CodeCadException::class.java) { CodeCadEngine.compile("let a=1,; box(a,a,a)") }
    }

    @Test fun generatedMirrorInfersOnlySharedTranslationAnchorsAndPersistsThem() {
        val code = """let p=1
            translate(0,0,p){ box(.1,.2,.1) }
            mirror("z"){ let end=p+.2+.1; translate(0,0,end){box(.1,.2,.1)} }
        """.trimIndent()
        val (model, report) = CodeCadEngine.compileGeneratedToModel("梁",code)
        assertEquals(.7f, report.emissionBounds.last().center.z, .001f)
        assertEquals(model.parts,CodeCadEngine.compile(model.code).parts)
        assertEquals(-1.3f, CodeCadEngine.compile(code).emissionBounds.last().center.z,.001f)
        val explicit = code.replace("mirror(\"z\")","mirror(\"z\",0)")
        assertEquals(-1.3f, CodeCadEngine.compileGeneratedToModel("梁",explicit).second.emissionBounds.last().center.z,.001f)
    }

    @Test fun pivotLivesInParentFrameAndFollowsLoopVariables() {
        val report = CodeCadEngine.compileGeneratedToModel("双列","""
            translate(2,0,0) { for(i in 0..<2) {
              let c = i + .5
              translate(c,0,0) { box(.1,.1,.1) }
              mirror("x") { translate(c-.2,0,0) { box(.1,.1,.1) } }
            } }
        """.trimIndent()).second
        assertEquals(2.7f,report.emissionBounds[2].center.x,.001f)
        assertEquals(3.7f,report.emissionBounds[5].center.x,.001f)
    }

    @Test fun foldedSheetsKeepTheirHingeAndBothSurfaces() {
        val report = CodeCadEngine.compileGeneratedToModel("折面","""
            let a=[0,0,0]
            let b=[1,0,0]
            facet(a,b,[0,1,0],thickness=.02)
            facet(b,a,[0,.5,1])
        """.trimIndent()).second
        assertEquals(2,report.emissionBounds.size)
        assertEquals(-.01f,report.emissionBounds.first().min.z,.0001f)
        assertEquals(.01f,report.emissionBounds.first().max.z,.0001f)
        assertEquals(16,report.parts.sumOf { it.indices.size/3 })
        for (bad in listOf("[2,0,0]", "[0,0,0]", "[0,1,0],0")) {
            assertThrows(CodeCadException::class.java) { CodeCadEngine.compile("facet([0,0,0],[1,0,0],$bad)") }
        }
    }

    @Test fun generatedRailsMayAccumulatePathPointsWithinBudget() {
        val rail = CodeCadEngine.compileGeneratedToModel("扶手","""
            let pts=[]
            for(i in 0..<8) {
                let a=radians(45*i)
                pts=pts+[[cos(a),degrees(a)/225,sin(a)]]
            }
            tube(pts,.05,8)
        """.trimIndent()).second
        assertTrue(rail.emissionBounds.single().max.y > 1.35f)
        val error = assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compile("let x=[1]; for(i in 0..<14){ x=x+x }; box(1,1,1)")
        }
        assertTrue(error.message.orEmpty().contains("4096"))
    }

    @Test fun mirroredSupportsAllowMaterialValuesButCannotSwallowTransforms() {
        val report = CodeCadEngine.compileGeneratedToModel("支架", """
            let steel = material(.25,.3,.4)
            let xs = [-1,1]
            for (x in xs) {
                translate(x,.5,0) { box(.1,1,.1) { steel } }
            }
            translate(0,1,0) { box(2.2,.1,.1) { material(.75,.7,.6) } }
        """.trimIndent()).second
        assertEquals(3, report.emissionBounds.size)
        assertEquals(setOf(-1f, 0f, 1f), report.emissionBounds.map { it.center.x }.toSet())
        assertEquals(2, report.parts.map { it.color }.distinct().size)
        for (source in listOf("for (i in 3) { box(1,1,1) }", "box(1,1,1){material(.4,.3,.2);box(1,1,1)}",
            "let m = material(2,.1,.2); box(1,1,1){m}", "let m=1; box(1,1,1){m}")) {
            assertThrows(CodeCadException::class.java) { CodeCadEngine.compileGeneratedToModel("invalid",source) }
        }
    }

    @Test fun generatedColumnsUseTheRequestedHeightsAndSupportNestedCoordinateLists() {
        val source = """
            let heights = [1.90,2.48,3.05,3.62,4.20,3.62,3.05,2.48,1.90]
            for (i in 0..<9) {
              let hh = heights[i]
              translate((i-4)*.55, hh/2, 0) { box(.28,hh,.28) }
            }
        """
        val report = CodeCadEngine.compileGeneratedToModel("columns", source).second
        assertEquals(9, report.emissionBounds.size)
        val expected = listOf(1.90f,2.48f,3.05f,3.62f,4.20f,3.62f,3.05f,2.48f,1.90f)
        assertEquals(expected, report.emissionBounds.map { it.max.y })
        val nested = CodeCadEngine.compile("""
            let pairs = [[1,2],[3,4]]
            let i = 0
            translate(-pairs[i+1][0]*2,0,0) { box(([2,3])[i],append([1],4)[1],pairs[i][1]) }
        """)
        val bounds = nested.emissionBounds.single()
        assertEquals(-6f, bounds.center.x, 1e-5f)
        assertEquals(4f, bounds.max.y, 1e-5f)
        assertEquals(1f, bounds.max.z, 1e-5f)
    }

    @Test fun arrayReadsFailAtTheirSourceLineWithoutTruncationOrRounding() {
        for ((script, hint) in listOf(
            "box(a[-1],1,1)" to "越界",
            "box(a[2],1,1)" to "越界",
            "box(a[9999999999999],1,1)" to "越界",
            "box([][0],1,1)" to "越界",
            "box(a[.5],1,1)" to "整数",
            "box(a[true],1,1)" to "数值",
            "box(a[0][0],1,1)" to "只能对数组",
            "box(a[0,1,1)" to "缺少",
            "a[0]=2" to "只读"
        )) {
            val error = assertThrows(CodeCadException::class.java) { CodeCadEngine.compile("let a=[1,2]\n$script") }
            assertEquals(script, 2, error.line)
            assertTrue(error.message, error.message.orEmpty().contains(hint))
        }
    }

    @Test fun generatedScriptsResolveThreeArgCylinderAndKeepSavedFrustaCompatible() {
        val source = "let column_r=.125; let column_h=1.3\ncylinder(column_r,column_h,12)"
        val legacy = CodeCadEngine.compileToModel("old", source).second
        assertEquals(12f, legacy.emissionBounds.single().max.y, 1e-5f)
        assertEquals(CodeCadEngine.compile("cylinder(.125,1.3,12,24)").parts, legacy.parts)
        val (generated, genResolved) = CodeCadEngine.compileGeneratedToModel("new", source)
        val reopened = CodeCadEngine.compileToModel("new", generated.code).first
        assertEquals(generated.parts, reopened.parts)
        assertEquals(generated.code, reopened.code)
        assertEquals(1.3f, genResolved.emissionBounds.single().max.y, 1e-5f)
        assertEquals(CodeCadEngine.compile("cylinder(.125,.125,1.3,12)").parts, genResolved.parts)
        val taperFrustum = CodeCadEngine.compileGeneratedToModel("frustum", "frustum(.2,.1,1.6,24)").second
        assertEquals(CodeCadEngine.compile("cylinder(.2,.1,1.6,24)").parts, taperFrustum.parts)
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
