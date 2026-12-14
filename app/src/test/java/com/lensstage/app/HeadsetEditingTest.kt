package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.SetState
import org.junit.Assert.*
import org.junit.Test

class HeadsetEditingTest {
    @Test fun tableViewsChangeOnlyPresentationAndCycleBack() {
        val initial = SetState(fullSet = true)
        val close = initial.copy(tableView = initial.tableView.next())
        val wide = close.copy(tableView = close.tableView.next())
        assertTrue(close.miniatureScale > initial.miniatureScale)
        assertTrue(wide.miniatureScale < initial.miniatureScale)
        assertEquals(initial.tableView, wide.tableView.next())
        assertEquals(initial.camera,close.camera)
        assertEquals(initial.miniatureDeck,close.miniatureDeck)
        assertTrue(close.tableView.depth > initial.tableView.depth)
    }

    @Test fun pickingCanReachAnActorBehindAnArbitraryMeshAndExcludeTheShell() {
        val block = Prop(2, CodeCadEngine.compileToModel("柜子", "box(2,2,1)").first, V3())
        val props = listOf(stock(1,Asset.SEATED,V3()), block, block.copy(id=3,buildRole=BuildRole.SHELL),
            stock(4,Asset.SOFT,V3(y=2f)))
        fun ids(mode: TablePick) = props.filter { it.canPick(mode,2) }.map { it.id }
        assertEquals(listOf(1,2,4),ids(TablePick.ALL))
        assertEquals(listOf(1,4),ids(TablePick.CAST))
        assertEquals(listOf(2),ids(TablePick.SELECTED))
        val state = SetState(props=props,selected=2,tablePick=TablePick.SELECTED)
        assertEquals(TablePick.ALL,state.copy(props=props.filterNot { it.id == 2 }).activePick)
        assertEquals(TablePick.ALL,state.copy(props=listOf(block),tablePick=TablePick.CAST).activePick)
    }

    @Test fun aSteadyHandCannotCreepPastQuarterTravel() {
        val start = V3(-1f, .5f, 2f)
        val target = start + V3(2f,0f,-1f)
        for (fine in listOf(true,false)) {
            var position = start
            repeat(90) { position += tableRayDelta(start,target,position,fine) }
            val expected = if (fine) .25f else 1f
            assertEquals(start.x + 2f*expected,position.x,.0021f)
            assertEquals(start.z - expected,position.z,.0021f)
            assertEquals(start.y,position.y,.0001f)
        }
    }

    @Test fun levelTableKeepsItsUndersideInPlaceWhileZooming() {
        val initial = SetState()
        val mount = TableAlignment()
        assertEquals(-46, mount.shift(-50).baseCm)
        assertEquals(0, mount.shift(60).baseCm)
        assertEquals(15f, initial.tableTilt, 0f)
        for (view in TableView.entries) for (full in listOf(true, false)) {
            val flat = initial.copy(tableAlignment = mount, tableView = view, fullSet = full)
            val deck = flat.miniatureDeck
            val base = flat.tableSurfaceY + (deck.center.y - deck.size.y / 2) * flat.miniatureScale
            assertEquals(-.36f, base, .00001f)
            assertEquals(0f, flat.tableTilt, 0f)
            assertEquals(initial.camera, flat.camera)
            assertEquals(.01f, flat.copy(tableAlignment = mount.shift(1)).tableSurfaceY - flat.tableSurfaceY, .00001f)
        }
    }
}
