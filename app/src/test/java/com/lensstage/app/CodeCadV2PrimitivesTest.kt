package com.lensstage.app

import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.MeshPrimitives
import com.lensstage.app.domain.RawGeometry
import com.lensstage.app.domain.SectionLoft
import com.lensstage.app.domain.V3
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeCadV2PrimitivesTest {
    private fun boundsOf(geo: RawGeometry): Pair<V3, V3> {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (i in geo.positions.indices step 3) {
            val x = geo.positions[i]
            val y = geo.positions[i + 1]
            val z = geo.positions[i + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }
        return V3(minX, minY, minZ) to V3(maxX, maxY, maxZ)
    }

    private fun assertOutwardUnitNormals(geo: RawGeometry, label: String) {
        assertTrue(label, geo.positions.all(Float::isFinite))
        assertTrue(label, geo.normals.all(Float::isFinite))
        assertTrue(label, geo.indices.isNotEmpty())
        for (i in geo.normals.indices step 3) {
            val nx = geo.normals[i]
            val ny = geo.normals[i + 1]
            val nz = geo.normals[i + 2]
            assertEquals(label, 1f, sqrt(nx * nx + ny * ny + nz * nz), 1e-3f)
        }
        for (t in geo.indices.indices step 3) {
            val i0 = geo.indices[t] * 3
            val i1 = geo.indices[t + 1] * 3
            val i2 = geo.indices[t + 2] * 3
            val ax = geo.positions[i0]; val ay = geo.positions[i0 + 1]; val az = geo.positions[i0 + 2]
            val ux = geo.positions[i1] - ax; val uy = geo.positions[i1 + 1] - ay; val uz = geo.positions[i1 + 2] - az
            val vx = geo.positions[i2] - ax; val vy = geo.positions[i2 + 1] - ay; val vz = geo.positions[i2 + 2] - az
            val gnx = uy * vz - uz * vy
            val gny = uz * vx - ux * vz
            val gnz = ux * vy - uy * vx
            val dot = gnx * geo.normals[i0] + gny * geo.normals[i0 + 1] + gnz * geo.normals[i0 + 2]
            assertTrue("$label triangle $t inverted (dot=$dot)", dot > 0f)
        }
    }

    @Test
    fun roundedBoxPreservesExactEnvelopeAndOutwardWinding() {
        val geo = MeshPrimitives.roundedBox(1.4f, 0.76f, 0.85f, 0.025f)
        val (min, max) = boundsOf(geo)
        assertEquals(-0.70f, min.x, 1e-4f)
        assertEquals(0.70f, max.x, 1e-4f)
        assertEquals(-0.38f, min.y, 1e-4f)
        assertEquals(0.38f, max.y, 1e-4f)
        assertEquals(-0.425f, min.z, 1e-4f)
        assertEquals(0.425f, max.z, 1e-4f)
        assertOutwardUnitNormals(geo, "roundedBox")
    }

    @Test
    fun discRingTaperRodWedgeArcTubeAndDomeHaveValidOrientedGeometry() {
        val discZ = MeshPrimitives.disc(0.3f, 0.04f, "z", 24)
        val (dzMin, dzMax) = boundsOf(discZ)
        assertEquals(0.6f, dzMax.x - dzMin.x, 1e-3f)
        assertEquals(0.6f, dzMax.y - dzMin.y, 1e-3f)
        assertEquals(0.04f, dzMax.z - dzMin.z, 1e-4f)
        assertOutwardUnitNormals(discZ, "discZ")

        val ringX = MeshPrimitives.ring(0.25f, 0.03f, "x", 24)
        val (rxMin, rxMax) = boundsOf(ringX)
        assertEquals(0.06f, rxMax.x - rxMin.x, 2e-3f)
        assertEquals(0.56f, rxMax.y - rxMin.y, 5e-3f)
        assertOutwardUnitNormals(ringX, "ringX")

        val rod = MeshPrimitives.taperRod(V3(0f, 0f, 0f), V3(0.4f, 0.8f, 0.2f), 0.03f, 0.015f, 12, 0.005f)
        assertOutwardUnitNormals(rod, "taperRod")

        val wedge = MeshPrimitives.wedge(0.8f, 0.4f, 0.6f)
        val (wMin, wMax) = boundsOf(wedge)
        assertEquals(0.8f, wMax.x - wMin.x, 1e-3f)
        assertEquals(0.4f, wMax.y - wMin.y, 1e-3f)
        assertEquals(0.6f, wMax.z - wMin.z, 1e-3f)
        assertOutwardUnitNormals(wedge, "wedge")

        val arc = MeshPrimitives.arcTube(V3(0f, 0.5f, 0f), 0.2f, -60f, 60f, 0.015f, "z", 12)
        assertOutwardUnitNormals(arc, "arcTube")

        val canopy = MeshPrimitives.dome(0.65f, 0.25f, 20, 0.014f)
        val (cMin, cMax) = boundsOf(canopy)
        assertEquals(0f, cMin.y, 0.015f)
        assertEquals(0.25f, cMax.y, 1e-3f)
        assertOutwardUnitNormals(canopy, "dome")
    }

    @Test
    fun hollowOpenLatheBuildsInnerWallAndRimBridgeWithoutSolidCap() {
        val cup = MeshPrimitives.lathe(listOf(0f to 0f, 0.040f to 0f, 0.046f to 0.095f), 20, open = true, thickness = 0.007f)
        assertOutwardUnitNormals(cup, "openCup")
        val (_, cMax) = boundsOf(cup)
        assertEquals(0.095f, cMax.y, 1e-4f)
        // Center top (0, 0.095, 0) must not contain a solid cap vertex at r=0 near y=0.095.
        val hasCenterTopCap = (0 until cup.positions.size / 3).any { i ->
            val x = cup.positions[i * 3]
            val y = cup.positions[i * 3 + 1]
            val z = cup.positions[i * 3 + 2]
            abs(x) < 1e-3f && abs(z) < 1e-3f && abs(y - 0.095f) < 5e-3f
        }
        assertTrue(!hasCenterTopCap)
    }

    @Test
    fun sectionLoftSupportsApexCapsAndClosingDuplicatesWhilePreservingStrictRejects() {
        val pyramid = SectionLoft.build(
            listOf(
                listOf(V3(-0.5f, 0f, -0.5f), V3(0.5f, 0f, -0.5f), V3(0.5f, 0f, 0.5f), V3(-0.5f, 0f, 0.5f), V3(-0.5f, 0f, -0.5f)),
                listOf(V3(0f, 1f, 0f), V3(0f, 1f, 0f), V3(0f, 1f, 0f), V3(0f, 1f, 0f), V3(0f, 1f, 0f)),
            ),
            line = 1,
        )
        assertOutwardUnitNormals(pyramid, "apexPyramid")
        val (_, max) = boundsOf(pyramid)
        assertEquals(1f, max.y, 1e-4f)
        assertThrows(CodeCadException::class.java) {
            SectionLoft.build(
                listOf(
                    listOf(V3(0f, 0f, 0f), V3(1f, 0f, 0f), V3(0f, 1f, 0f)),
                    listOf(V3(0.5f, 0.5f, 0.5f), V3(0.5f, 0.5f, 0.5f), V3(0.5f, 0.5f, 0.5f)),
                    listOf(V3(0f, 0f, 1f), V3(1f, 0f, 1f), V3(0f, 1f, 1f)),
                ),
                line = 2,
            )
        }
    }
}
