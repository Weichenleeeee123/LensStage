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

    @Test fun relativeSpatialFieldsNearUnderOpenDegSevenMeshesAndSetDressing() {
        val rich = """{"beat":"棚下等候","room":[8,3.5,7],"set_dressing":"咖啡馆墙面挂画、边柜瓶罐与绿植",
            "nodes":[
                {"id":"kiosk","kind":"mesh","at":[0,0,0],"size":[2,2.5,2]},
                {"id":"guest","kind":"actor","pose":"SEATED","near":"kiosk","side":"front","gap":0.2,"under":"kiosk","at":[0,0,1.2]},
                {"id":"door","kind":"door","wall":"back","open_deg":25,"at":[-1,0,-4]},
                {"id":"m2","kind":"mesh","at":[-2,0,0]},
                {"id":"m3","kind":"mesh","at":[-1,0,0]},
                {"id":"m4","kind":"mesh","at":[1,0,0]},
                {"id":"m5","kind":"mesh","at":[2,0,0]},
                {"id":"m6","kind":"mesh","at":[3,0,0]},
                {"id":"m7","kind":"mesh","at":[3.5,0,0]}
            ]}"""
        val graph = decodeDirectorGraph(JSONObject(rich), Style.SUN)
        assertEquals("kiosk", graph.nodes[1].near)
        assertEquals("front", graph.nodes[1].side)
        assertEquals(0.2f, graph.nodes[1].gap!!, 1e-4f)
        assertEquals("kiosk", graph.nodes[1].under)
        assertEquals(25f, graph.nodes[2].openDeg, 1e-4f)
        assertEquals("咖啡馆墙面挂画、边柜瓶罐与绿植", graph.setDressing)
        assertEquals("", decodeDirectorGraph(JSONObject(plan), Style.SUN).setDressing)

        val tooManyMeshes = rich.replace("]}", """,{"id":"m8","kind":"mesh","at":[4,0,0]}]}""")
        assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(JSONObject(tooManyMeshes), Style.SUN) }

        val badNear = rich.replace("\"near\":\"kiosk\"", "\"near\":\"missing\"")
        assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(JSONObject(badNear), Style.SUN) }

        val badUnder = rich.replace("\"under\":\"kiosk\"", "\"under\":\"guest\"")
        assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(JSONObject(badUnder), Style.SUN) }

        val badSide = rich.replace("\"side\":\"front\"", "\"side\":\"diagonal\"")
        assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(JSONObject(badSide), Style.SUN) }

        // Duplicate chair within 0.65m of a SEATED actor must be rejected even if coordinates differ slightly.
        val nearbyChair = """{"nodes":[
            {"id":"guest","kind":"actor","pose":"SEATED","at":[0,0,1]},
            {"id":"stool","name":"木凳","kind":"block","at":[0.3,0,1.2]}
        ]}"""
        assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(JSONObject(nearbyChair), Style.SUN) }
    }
}
