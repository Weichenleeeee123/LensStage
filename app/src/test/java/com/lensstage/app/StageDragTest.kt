package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.*
import org.junit.Test

class StageDragTest {
    @Test fun horizontalDragKeepsRaisedPropHeightAndClampsRotatedFootprint() {
        val model = CodeCadEngine.compileToModel("长台", "translate(1,0,1) { box(4,1,2) }").first
        val raised = Prop(1, model, V3(0f, 1.2f, 0f), V3(y = 51f))
        val topRight = moveStageProp(raised, V3(80f, -40f, -80f))
        val bottomLeft = moveStageProp(topRight, V3(-80f, 40f, 80f))
        for (prop in listOf(topRight, bottomLeft)) {
            assertEquals(raised.position.y, prop.position.y, 0f)
            assertEquals(raised.scale, prop.scale, 0f)
            assertTrue(insideStageDeck(prop))
        }
        assertTrue(topRight.position.x > 0f && topRight.position.z < 0f)
        assertTrue(bottomLeft.position.x < 0f && bottomLeft.position.z > 0f)
    }

    @Test fun lightsKeepThreeAxisInputWithDeckAndHeightLimits() {
        val light = stock(1, Asset.AMBER, V3(1f, 3.5f, 1f))
        val high = moveStageProp(light, V3(90f, 30f, 90f))
        val low = moveStageProp(high, V3(-90f, -30f, -90f))
        assertEquals(6f, high.position.y, 0f)
        assertEquals(1.8f, low.position.y, 0f)
        assertTrue(insideStageDeck(high) && insideStageDeck(low))
        assertEquals(V3(2f, 5f), stageDragInput(V3(2f, 5f), tabletop = false))
    }

    @Test fun spatialDragRetainsTheSdkDeltaWithoutSynthesizingDepth() {
        val vertical = V3(3f, 12f, .1f)
        assertEquals(vertical, stageDragInput(vertical, tabletop = false))
        val real = V3(3f, 12f, 1f)
        assertEquals(real, stageDragInput(real, tabletop = false))
        assertNull(stageDragInput(V3(x = Float.NaN), tabletop = false))
    }

    @Test fun onlyUntrackedPointersMapScreenHeightToDepth() {
        val pointer = StageDragInput(untrackedPointer = true)
        assertEquals(V3(3f, 0f, -12f), pointer.pixels(V3(3f, 12f, .1f), tabletop = false, untrackedPointer = true))
        assertEquals(V3(-3f, 0f, 12f), pointer.pixels(V3(-3f, -12f), tabletop = false, untrackedPointer = true))

        val hand = StageDragInput(untrackedPointer = false)
        val handMotion = V3(3f, 12f, .1f)
        assertEquals(handMotion, hand.pixels(handMotion, tabletop = false, untrackedPointer = false))
        assertEquals(handMotion, hand.pixels(handMotion, tabletop = false, untrackedPointer = true))
        assertFalse(hand.planar)
    }

    @Test fun trackingAndGenuineDepthStaySpatialForTheRestOfTheDrag() {
        val tracked = StageDragInput(untrackedPointer = true)
        val depth = StageDragInput(untrackedPointer = true)
        val vertical = V3(y = 12f)
        val trueDepth = V3(y = 12f, z = 1f)
        assertEquals(vertical, tracked.pixels(vertical, tabletop = false, untrackedPointer = false))
        assertEquals(trueDepth, depth.pixels(trueDepth, tabletop = false, untrackedPointer = true))
        for (input in listOf(tracked, depth)) {
            assertFalse(input.planar)
            assertEquals(vertical, input.pixels(vertical, tabletop = false, untrackedPointer = true))
        }
    }

    @Test fun rayKeepsInitialGrabOffsetAndRejectsGrazingDistantOrRearHits() {
        val start = V3(1f, 1f, -1f)
        val ray = StageDragRay(V3(0f, 3f, 4f), V3(0f, -2f, -4f), 8f)
        val anchor = checkNotNull(FloorDragAnchor.start(start, ray))
        assertEquals(start, anchor.target(ray))
        assertEquals(V3(2f, 1f, -2f), anchor.target(ray.copy(direction = V3(1f, -2f, -5f))))
        assertNull(anchor.target(ray.copy(direction = V3(0f, -.01f, -1f))))
        assertNull(anchor.target(ray.copy(direction = V3(0f, 2f, -4f))))
        assertNull(anchor.target(ray.copy(direction = V3(0f, -1f, -6f))))
    }

    @Test fun gestureSelectsOnLockBeforeAnyMovementAndOnlyOnce() {
        val store = LensStageStore
        store.resetSet()
        try {
            store.add(Asset.GLANCE)
            store.add(Asset.STANDOFF)
            val before = store.state.value
            val id = before.props.first().id
            val gesture = PropGestureTarget()
            var selections = 0
            fun select(candidate: Int) {
                selections++
                store.select(candidate)
            }
            assertTrue(gesture.lock(id, before.selected, ::select))
            assertEquals(id, store.state.value.selected)
            assertEquals(before.props, store.state.value.props)
            assertFalse(gesture.lock(before.selected, id, ::select))
            gesture.clear()
            assertTrue(gesture.lock(id, store.state.value.selected, ::select))
            assertEquals(1, selections)
        } finally {
            store.resetSet()
        }
    }

    @Test fun tabletopDeadZonePrecedesInverseScaleAndReleaseDiscardsRemainder() {
        assertNull(stageDragInput(V3(.1f, -.2f, .1f), tabletop = true))
        assertEquals(V3(y = .4f), stageDragInput(V3(y = .4f), tabletop = true))
        val filter = GestureDeltaFilter(response = TABLE_DRAG_RESPONSE)
        val applied = filter.push(V3(x = 1f))
        assertEquals(.84f, applied.x, .00001f)
        filter.clear()
        assertEquals(V3(), filter.drain())
        assertEquals(applied, filter.push(V3(x = 1f)))
    }
}
