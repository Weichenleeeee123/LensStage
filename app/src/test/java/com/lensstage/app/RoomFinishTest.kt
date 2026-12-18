package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RoomFinishTest {
    private fun scene(finish: String, dressing: String = "层次陈设") = decodeDirectorGraph(JSONObject("""
        {"room":[8,3.2,7],"finish":"$finish","set_dressing":"$dressing","focus":"a",
          "nodes":[{"id":"a","kind":"actor","at":[0,0,1]},
            {"id":"exit","kind":"door","wall":"back","at":[0,0,-4],"size":[1.2,2.2,0.15]},
            {"id":"side","kind":"door","wall":"left","at":[-3.8,0,-2],"size":[1.2,2.2,0.15]}],
          "relations":[{"kind":"visible","subject":"a","target":"exit"},
            {"kind":"path","subject":"a","target":"exit"}]}
    """),Style.SUN)

    @Test fun preservesDoorsAndActorsAndFitsRemainingBudget() {
        for (style in listOf("wood","industrial","stone")) {
            val graph = scene(style)
            val layout = DirectorLayout(graph)
            val items = layout.arrangeActors(layout.snapshots())
            val target = propBounds(items.first()).center
            val dressed = layout.finishRoom(items,graph,32)
            assertEquals(items.size+1,dressed.size)
            assertEquals(items.take(3),dressed.take(3))
            assertEquals(items,layout.finishRoom(items,graph,32,10,10))
            assertTrue(inspectRelations(dressed,graph.relations,graph.camera,target).all { it.isEmpty() })
            val floor = dressed.last()
            assertEquals(BuildRole.SHELL,floor.buildRole)
            assertTrue(propBounds(floor).max.y in 0f.. .005f)
            assertTrue((floor.model as Model.CodeMesh).parts.map { it.color }.distinct().size >= 3)
            val walls = dressed.drop(3).take(3)
            assertTrue(walls.all { (it.model as Model.CodeMesh).parts.map { p -> p.color }.distinct().size >= 3 })
            assertFalse(SightProp(walls[0]).blocks(V3(0f,.6f,0f),V3(0f,.6f,-5f)))
            assertFalse(SightProp(walls[1]).blocks(V3(0f,.6f,-2f),V3(-5f,.6f,-2f)))
        }
    }

    @Test fun explicitMinimalismKeepsPlainShell() {
        for (graph in listOf(scene("none"),scene("wood",""))) {
            val layout = DirectorLayout(graph)
            val original = layout.snapshots()
            assertSame(original,layout.finishRoom(original,graph,32))
        }
    }

    @Test fun infersSemanticRoomFinishFromScriptWhenAutoInDaylight() {
        fun autoGraph(beat: String, dressing: String = "层次陈设") = decodeDirectorGraph(JSONObject("""
            {"room":[9,3.6,8],"style":"SUN","beat":"$beat","set_dressing":"$dressing","focus":"a",
              "nodes":[{"id":"a","kind":"actor","at":[0,0,1]}]}
        """), Style.SUN)

        val garage = autoGraph("老修车铺里师傅俯身检查轿车")
        val garageProps = DirectorLayout(garage, "光线温暖的老修车铺，老师傅蹲在一辆轿车旁修车").let {
            it.finishRoom(it.arrangeActors(it.snapshots()), garage, 32, script = "光线温暖的老修车铺")
        }
        val garageFloor = garageProps.last().model as Model.CodeMesh
        val garageFloorColors = garageFloor.parts.mapNotNull { it.color }
        // Industrial floor uses cool concrete grays (blue >= red), NEVER warm brown wood planks!
        assertTrue(garageFloorColors.any { it.z >= it.x })

        val gallery = autoGraph("美术馆展厅里的雕塑与观众")
        val galleryFinish = resolveRoomFinish(gallery, "现代美术馆展厅")
        assertEquals(Finish.STONE, galleryFinish)

        val inn = autoGraph("山城老旅店大堂", "前台摆件")
        assertEquals(Finish.WOOD, resolveRoomFinish(inn, "老旅店大堂前台"))
    }
}
