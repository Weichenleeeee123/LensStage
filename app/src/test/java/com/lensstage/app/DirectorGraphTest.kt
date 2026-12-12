package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DirectorGraphTest {
    private val plan = """{"beat":"坐在窗边等候，抬头看到门","room":[8,3,7],
        "nodes":[{"id":"guest","kind":"actor","pose":"SEATED","at":[-1,0,1]},
        {"id":"entry","name":"入口","kind":"door","wall":"back","at":[1,0,-4]},
        {"id":"lamp","name":"折纸灯","kind":"mesh","at":[-2,0,-2]},
        {"id":"lamp2","copyOf":"lamp","at":[2,0,-2]}],
        "focus":"guest","relations":[{"kind":"visible","subject":"guest","target":"entry"}]}"""
    @Test fun preserveIntentAndIndependentCopies() {
        val graph = decodeDirectorGraph(JSONObject(plan),Style.SUN)
        assertEquals(0,graph.focus)
        assertEquals(Asset.SEATED,graph.nodes[0].pose)
        assertEquals("back",graph.nodes[1].wall)
        assertEquals("lamp",graph.nodes[3].copyOf)
        assertEquals(listOf(BlockingIntent("visible",0,1)),graph.relations)
        assertEquals(1,graph.nodes.count { it.role == BuildRole.HERO })
    }
    @Test fun rejectUnknownReferencesAndDuplicateIds() {
        for (bad in listOf(plan.replace("\"target\":\"entry\"","\"target\":\"lost\""),
            plan.replace("lamp2","guest"),plan.replace("visible","peek"),
            plan.replace("SEATED","BOGUS"),plan.replace("copyOf\":\"lamp","copyOf\":\"missing"))) {
            assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(JSONObject(bad),Style.SUN) }
        }
    }
    @Test fun namedEditsNeverDefaultToAnotherMesh() {
        val part = CodeCadEngine.compileToModel("test","box(1,1,1)").first
        val props = listOf(Prop(4,part,V3(),buildRole=BuildRole.HERO),Prop(7,part,V3(x=3f)))
        val patch = SceneBlueprintClient().decodeScenePatch(
            """{"action":"patch","refine_id":7,"refine_hero":"抬高右边的灯罩"}""") as SceneIntent.Patch
        assertEquals(7,patch.value.refinementTarget(props)?.id)
        assertNull(patch.value.refinementTarget(props.take(1)))
    }
}
