package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import org.json.JSONArray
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

    @Test fun behindSwapsFacingActorsDespiteCameraVisibleLinksAndAcceptsRoomShellRequirement() {
        val reception = JSONObject("""
            {
              "requirements": [
                {"text": "旅店前台", "ids": ["room_shell"], "count": 1},
                {"text": "接待员", "ids": ["clerk"], "count": 1},
                {"text": "客人", "ids": ["guest"], "count": 1},
                {"text": "入口", "ids": ["entrance"], "count": 1}
              ],
              "room": [9, 3.5, 8],
              "nodes": [
                {"id": "clerk", "kind": "actor", "pose": "STANDOFF", "at": [0.4, 0, -1.5]},
                {"id": "guest", "kind": "actor", "pose": "STANDOFF", "at": [0.4, 0, 0.5]},
                {"id": "entrance", "kind": "door", "wall": "back", "at": [0.4, 0, -4.0]}
              ],
              "relations": [
                {"kind": "facing", "subject": "clerk", "target": "guest"},
                {"kind": "facing", "subject": "guest", "target": "clerk"},
                {"kind": "behind", "subject": "entrance", "target": "guest"},
                {"kind": "visible", "subject": "camera", "target": "clerk"},
                {"kind": "visible", "subject": "camera", "target": "guest"}
              ]
            }
        """.trimIndent())
        val graph = decodeDirectorGraph(reception, Style.SUN)
        // clerk & guest positions should swap so guest (z < 0 -> back to entrance) satisfies behind(entrance, guest)
        assertTrue(graph.nodes[0].at.z > graph.nodes[1].at.z)

        val wrappedRoom = JSONObject("""
            {
              "room": [8, 3.5, 7],
              "nodes": [
                {"id": "hall", "kind": "mesh", "at": [0, 0, -0.75], "size": [8, 3.5, 7]},
                {"id": "actor", "kind": "actor", "at": [0, 0, 0]}
              ]
            }
        """.trimIndent())
        val layout = DirectorLayout(decodeDirectorGraph(wrappedRoom, Style.SUN))
        val hallProp = layout.snapshots().first()
        assertEquals(BuildRole.SHELL, hallProp.buildRole)
        assertTrue(propBounds(hallProp).max.y <= .02f)

        checkCoverage(
            JSONArray("""[{"text":"远一点拍，两个全身和棚顶都要在画面里","ids":["person_a","person_b","canopy"],"count":1}]"""),
            setOf("person_a", "person_b", "canopy"),
            setOf("person_a", "person_b"),
        )
        assertThrows(CustomMeshUnavailable::class.java) {
            checkCoverage(
                JSONArray("""[{"text":"小凳子","ids":["stool"],"count":3}]"""),
                setOf("stool"),
            )
        }

        val underRelation = JSONObject("""
            {
              "nodes": [
                {"id": "vendor", "kind": "actor", "pose": "STANDOFF", "at": [0, 0, 0]},
                {"id": "canopy", "kind": "mesh", "at": [0, 0, 0], "size": [3.0, 2.5, 2.4]}
              ],
              "relations": [
                {"kind": "under", "subject": "vendor", "target": "canopy"}
              ]
            }
        """.trimIndent())
        val underGraph = decodeDirectorGraph(underRelation, Style.SUN)
        assertEquals("canopy", underGraph.nodes[0].under)
        assertEquals(1, underGraph.relations.count { it.kind == "under" })

        val splitRoof = JSONObject("""
            {
              "nodes": [
                {"id": "person", "kind": "actor", "pose": "STANDOFF", "at": [0, 0, 0], "under": "canopy"},
                {"id": "canopy", "kind": "mesh", "at": [0, 0, 0], "size": [4.2, 0.35, 3.6]}
              ]
            }
        """.trimIndent())
        assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(splitRoof, Style.SUN) }

        val impossibleBehind = JSONObject("""
            {
              "room": [9, 4.0, 8],
              "nodes": [
                {"id": "car", "kind": "mesh", "at": [0, 0, -0.4], "size": [4.2, 1.5, 1.9]},
                {"id": "master", "kind": "actor", "pose": "STOOP", "at": [1.35, 0, 1.2]},
                {"id": "toolwall", "kind": "mesh", "at": [1.35, 0, -4.5], "size": [2.4, 2.0, 0.15]}
              ],
              "relations": [
                {"kind": "facing", "subject": "master", "target": "car"},
                {"kind": "behind", "subject": "toolwall", "target": "master"}
              ]
            }
        """.trimIndent())
        val behindErr = assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(impossibleBehind, Style.SUN) }
        assertTrue(behindErr.reason, "必须实质修改坐标" in behindErr.reason && "wall=\"right\"" in behindErr.reason)

        val validBehind = JSONObject("""
            {
              "room": [9, 4.0, 8],
              "nodes": [
                {"id": "car", "kind": "mesh", "at": [0, 0, 0.2], "size": [4.2, 1.5, 1.9]},
                {"id": "master", "kind": "actor", "pose": "STOOP", "at": [1.35, 0, -2.1]},
                {"id": "toolwall", "kind": "mesh", "at": [1.35, 0, -4.5], "wall": "back", "size": [2.4, 2.0, 0.15]}
              ],
              "relations": [
                {"kind": "facing", "subject": "master", "target": "car"},
                {"kind": "behind", "subject": "toolwall", "target": "master"}
              ]
            }
        """.trimIndent())
        assertEquals(3, decodeDirectorGraph(validBehind, Style.SUN).nodes.size)

        val midAirToolWall = JSONObject("""
            {
              "room": [9, 4.0, 8],
              "nodes": [
                {"id": "car", "kind": "mesh", "at": [0, 0, -0.4], "size": [4.2, 1.5, 1.9]},
                {"id": "master", "kind": "actor", "pose": "STOOP", "at": [-1.35, 0, 1.2]},
                {"id": "toolwall", "kind": "mesh", "at": [-1.35, 0.9, 2.6], "size": [2.4, 1.4, 0.12]}
              ]
            }
        """.trimIndent())
        assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(midAirToolWall, Style.SUN) }
    }

    @Test fun sightlineStraddlingRejectsMidSpanDockAndSideWallNormalizesWorldExtents() {
        val blockedPier = JSONObject("""
            {
              "nodes": [
                {"id": "dock", "name": "木栈道", "kind": "mesh", "at": [0, 0.25, 0.6], "size": [2.2, 0.5, 7.2]},
                {"id": "boat", "name": "小船", "kind": "mesh", "at": [2.05, 0.05, 1.1], "size": [1.35, 0.75, 3.6]},
                {"id": "person", "name": "坐着的人", "kind": "actor", "pose": "SEATED", "at": [-1.55, 0, -1.75]}
              ],
              "relations": [
                {"kind": "facing", "subject": "person", "target": "boat"},
                {"kind": "visible", "subject": "person", "target": "boat"}
              ]
            }
        """.trimIndent())
        val pierErr = assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(blockedPier, Style.SUN) }
        assertTrue(pierErr.reason, "视线" in pierErr.reason)

        // Reception standing across 1.1m counter and seated waitdoor across 0.73m table must stay valid.
        val receptionOk = JSONObject("""
            {
              "room": [9, 3.6, 8],
              "nodes": [
                {"id": "receptionist", "name": "接待员", "kind": "actor", "pose": "STANDOFF", "at": [-0.6, 0, -1.6]},
                {"id": "guest", "name": "客人", "kind": "actor", "pose": "STANDOFF", "at": [-0.6, 0, 0.9]},
                {"id": "counter", "name": "长柜台", "kind": "mesh", "at": [-0.6, 0, -0.35], "size": [3.6, 1.1, 0.8]},
                {"id": "entrance", "name": "入口", "kind": "door", "wall": "back", "at": [-0.6, 0, -4.75]}
              ],
              "relations": [
                {"kind": "visible", "subject": "receptionist", "target": "guest"},
                {"kind": "visible", "subject": "guest", "target": "receptionist"},
                {"kind": "behind", "subject": "entrance", "target": "guest"}
              ]
            }
        """.trimIndent())
        assertEquals(4, decodeDirectorGraph(receptionOk, Style.SUN).nodes.size)

        val waitdoorOk = JSONObject("""
            {
              "room": [9, 3.5, 8],
              "nodes": [
                {"id": "guest", "name": "顾客", "kind": "actor", "pose": "SEATED", "at": [0, 0, 1.5]},
                {"id": "table", "name": "木桌", "kind": "table", "at": [0, 0, 0.2], "size": [1.4, 0.73, 0.8]},
                {"id": "door", "name": "木门", "kind": "door", "wall": "back", "at": [0, 0, -4.2], "size": [1.3, 2.3, 0.2]}
              ],
              "relations": [
                {"kind": "visible", "subject": "guest", "target": "door"}
              ]
            }
        """.trimIndent())
        assertEquals(3, decodeDirectorGraph(waitdoorOk, Style.SUN).nodes.size)

        val sideToolWall = JSONObject("""
            {
              "room": [10, 4.2, 8],
              "nodes": [
                {"id": "toolwall", "name": "工具挂墙", "kind": "mesh", "wall": "left", "at": [-4.85, 1.0, -0.75], "size": [0.12, 1.6, 3.2], "yaw": 90}
              ]
            }
        """.trimIndent())
        val layout = DirectorLayout(decodeDirectorGraph(sideToolWall, Style.SUN))
        val norm = layout.nodes.single()
        assertEquals(3.2f, norm.size.x, 1e-4f)
        assertEquals(1.6f, norm.size.y, 1e-4f)
        assertEquals(0.12f, norm.size.z, 1e-4f)
        assertEquals(90f, norm.yaw, 1e-4f)
        assertEquals(-5f + 0.15f, norm.at.x, 1e-4f)

        // Broad flat river slab must not be rejected as blocked by a boat resting in it;
        // "near" inside relations must promote cleanly onto the subject node without throwing.
        val pierPlan = JSONObject("""
            {
              "nodes": [
                {"id": "river", "name": "河面", "kind": "block", "at": [0, -0.35, -4.2], "size": [13.2, 0.35, 5.2]},
                {"id": "dock", "name": "木栈道", "kind": "mesh", "at": [0.8, 0.25, -1.4], "size": [1.8, 0.35, 4.6]},
                {"id": "boat", "name": "小船", "kind": "mesh", "at": [-1.4, -0.05, -3.2], "size": [1.6, 0.75, 3.4]},
                {"id": "person", "name": "门前坐着的人", "kind": "actor", "pose": "SEATED", "at": [-2.2, 0.25, 2.6]}
              ],
              "relations": [
                {"kind": "facing", "subject": "person", "target": "river"},
                {"kind": "visible", "subject": "person", "target": "river"},
                {"kind": "near", "subject": "boat", "target": "dock", "side": "left", "gap": 0.2}
              ]
            }
        """.trimIndent())
        val pierGraph = decodeDirectorGraph(pierPlan, Style.SUN)
        assertEquals("dock", pierGraph.nodes[2].near)
        assertEquals("left", pierGraph.nodes[2].side)
        assertEquals(0.2f, pierGraph.nodes[2].gap!!, 1e-4f)
        assertTrue(pierGraph.relations.none { it.kind !in setOf("facing", "visible") })

        // Auto-inferred river support in DirectorLayout must still allow X separation even if boat crosses shoreline Z.
        val overhangLayout = DirectorLayout(decodeDirectorGraph(JSONObject("""
            {
              "nodes": [
                {"id": "river", "name": "河面", "kind": "block", "at": [0, -0.35, -2.2], "size": [13.2, 0.3, 5.6]},
                {"id": "dock", "name": "木栈道", "kind": "mesh", "at": [1.6, 0, 0.2], "size": [1.6, 0.5, 4.6]},
                {"id": "boat", "name": "小船", "kind": "mesh", "at": [2.7, 0, -0.6], "size": [1.5, 0.75, 3.4]}
              ]
            }
        """.trimIndent()), Style.SUN))
        val overhangProps = overhangLayout.snapshots()
        assertTrue(overhangLayout.notices.toString(), overhangLayout.notices.isEmpty())
        val dockBounds = propBounds(overhangProps[1])
        val boatBounds = propBounds(overhangProps[2])
        assertFalse(dockBounds.overlaps(boatBounds, -.005f))

        // Mid-air missing wall AND same-side behind violation must both surface together in Pass 1.
        val multiIssuePlan = JSONObject("""
            {
              "room": [9, 4, 8],
              "nodes": [
                {"id": "car", "name": "待修汽车", "kind": "mesh", "at": [0, 0, -0.5], "size": [4.2, 1.5, 1.9]},
                {"id": "master", "name": "师傅", "kind": "actor", "pose": "STOOP", "at": [-1.1, 0, 1.1]},
                {"id": "toolwall", "name": "工具墙", "kind": "mesh", "at": [0, 1.2, -4.55], "size": [3.6, 1.8, 0.12]}
              ],
              "relations": [
                {"kind": "facing", "subject": "master", "target": "car"},
                {"kind": "behind", "subject": "toolwall", "target": "master"}
              ]
            }
        """.trimIndent())
        val multiErr = assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(multiIssuePlan, Style.SUN) }
        assertTrue(multiErr.reason, "wall" in multiErr.reason)
        assertTrue(multiErr.reason, "必须实质修改坐标" in multiErr.reason)
    }

    @Test fun roomAliasesFloorWallSnapAndBehindPorchSightline() {
        val garagePlan = JSONObject("""
            {
              "room": [9, 4.2, 8],
              "requirements": [
                {"text": "小修车铺", "ids": ["shop"], "count": 1},
                {"text": "待修汽车", "ids": ["car"], "count": 1},
                {"text": "工具墙", "ids": ["toolwall"], "count": 1}
              ],
              "nodes": [
                {"id": "car", "name": "待修汽车", "kind": "mesh", "at": [0, 0, -0.5], "size": [4.2, 1.5, 1.9]},
                {"id": "master", "name": "师傅", "kind": "actor", "pose": "STOOP", "at": [-1.2, 0, -0.75]},
                {"id": "toolwall", "name": "工具墙", "kind": "mesh", "at": [-4.4, 0, -0.75], "size": [3.2, 2.0, 0.12]}
              ],
              "relations": [
                {"kind": "facing", "subject": "master", "target": "car"},
                {"kind": "behind", "subject": "toolwall", "target": "master"}
              ]
            }
        """.trimIndent())
        val garageGraph = decodeDirectorGraph(garagePlan, Style.SUN)
        assertEquals("left", garageGraph.nodes[2].wall)

        val porchSightlinePlan = JSONObject("""
            {
              "nodes": [
                {"id": "cabin", "name": "岸边小屋", "kind": "mesh", "at": [-3.2, 0, 1.6], "size": [3.4, 2.8, 3.0]},
                {"id": "dock", "name": "木栈道", "kind": "mesh", "at": [0, 0, 0.6], "size": [2.2, 0.5, 6.4]},
                {"id": "person", "name": "门前坐着的人", "kind": "actor", "pose": "SEATED", "at": [-2.1, 0, 0.35]}
              ],
              "relations": [
                {"kind": "facing", "subject": "person", "target": "dock"},
                {"kind": "visible", "subject": "person", "target": "dock"}
              ]
            }
        """.trimIndent())
        assertEquals(3, decodeDirectorGraph(porchSightlinePlan, Style.SUN).nodes.size)

        val combinedErrorsPlan = JSONObject("""
            {
              "room": [9, 4, 8],
              "requirements": [
                {"text": "缺失道具", "ids": ["missing_prop"], "count": 1}
              ],
              "nodes": [
                {"id": "toolwall", "name": "工具墙", "kind": "mesh", "at": [0, 1.2, -4.55], "size": [3.6, 1.8, 0.12]}
              ]
            }
        """.trimIndent())
        val combinedErr = assertThrows(CustomMeshUnavailable::class.java) { decodeDirectorGraph(combinedErrorsPlan, Style.SUN) }
        assertTrue(combinedErr.reason, "缺失道具" in combinedErr.reason)
        assertTrue(combinedErr.reason, "wall" in combinedErr.reason)
    }
}
