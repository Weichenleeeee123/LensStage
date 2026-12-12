package com.lensstage.app

import com.lensstage.app.domain.*
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

class DirectorPeekTest {
    private val camera = CameraSetup(Camera(V3(-.5f, 1.7f, 5.5f), pitch = -3.2461f, yaw = 4.6365f))
    private val reader = stock(0, Asset.STANDOFF, V3(2.2f, 0f, .3f))
    private val watcher = stock(1, Asset.GLANCE, V3(-2.4f, 0f, .2f)).copy(
        direction = DirectionTag("watcher", "在书架后偷看", listOf(DirectionLink("peek", "reader", "shelf")))
    )
    private fun box(id: Int, code: String, at: V3) =
        Prop(id, CodeCadEngine.compileToModel("set", code).first, at)
    private val shelf = box(2, "box(.5,2.2,3.2)", V3(-3.6f, 0f, -.6f))
    private val wall = box(7, "box(.14,3.6,7)", V3(-4.5f, 0f, -.75f))
    private val props = listOf(reader, watcher, shelf, wall)
    private val aim = propBounds(reader).center
    private val links = listOf(BlockingIntent("hidden", 0, 1, 2), BlockingIntent("peek", 1, 0, 2),
        BlockingIntent("frame", 1, 0), BlockingIntent("path", 1, 0))

    @Test fun libraryObserverRoundsShelfWithoutTurningReader() {
        val result = solveBlocking(props, links, camera, aim)
        val moved = result.props[1]
        val d = moved.position + watcher.position * -1f
        assertTrue("${moved.position} ${result.warnings}", hypot(d.x, d.z) in .51f..3f)
        assertTrue(insideStageDeck(moved))
        assertTrue(propBounds(wall).distance(propBounds(moved)) > 0f)
        assertEquals(reader, result.props[0])
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertTrue(inspectRelations(result.props, links, result.camera, aim).all { it.isEmpty() })
        assertTrue(inspectBlocking(result.props, links.take(1), result.camera, aim).any { "遮挡" in it })
        val watching = result.props.toMutableList().apply { set(0, reader.copy(rotation = V3(y = -80f))) }
        assertTrue(inspectRelations(watching, links, result.camera, aim)[0].any { "遮挡" in it })
        assertTrue(inspectBlocking(props, links, camera, aim).any { "掩身" in it })
    }

    @Test fun missingDirectionAndOutOfReachCoverStayUnsolved() {
        for (scene in listOf(listOf(reader, watcher.copy(direction = null), shelf, wall),
                listOf(reader, watcher, shelf.copy(position = V3(-6f, 0f, 0f))))) {
            val result = solveBlocking(scene, links, camera, aim)
            assertEquals(watcher.position, result.props[1].position)
            assertTrue(result.warnings.any { "掩身" in it })
        }
    }
}
