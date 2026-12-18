package com.lensstage.app

import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test

class DirectorBlockingTest {
    @Test fun mountedTargetSlidesAlongWallWithoutMovingActorsOrSacrificingCover() {
        val actor = stock(1,Asset.STANDOFF,V3(z=2f),180f)
        val divider = mesh(2,"box(.4,2,.15)")
        val sign = mesh(3,"box(.6,.8,.08)",V3(0f,1f,-3.6f))
        val links = listOf(BlockingIntent("visible",1,3))
        fun shot(extra: List<BlockingIntent>) = solveBlocking(listOf(actor,divider,sign),links + extra,
            camera,V3(y=1.4f,z=2f),room=V3(8f,3f,6f),wallTargets=mapOf(3 to V3(x=1f)))
        val moved = shot(emptyList())
        assertEquals(listOf(actor,divider),moved.props.take(2))
        assertNotEquals(0f,moved.props.last().position.x)
        assertEquals(sign.position.z,moved.props.last().position.z,.001f)
        assertTrue(moved.warnings.none { "视线" in it })
        assertEquals(sign,shot(listOf(BlockingIntent("hidden",1,3,2))).props.last())
    }

    @Test fun diagonalArrivalTurnsAtPortalButStillChecksTheThreshold() {
        val person = stock(1,Asset.STANDOFF,V3(-4f,0f,2.5f))
        val portal = mesh(2,"box(1,2,.12)")
        val wall = mesh(3,"panel(10,3,.14,[[0,0,1,2.2]])")
        val path = listOf(BlockingIntent("path",1,2))
        fun blocked(props: List<Prop>) = inspectBlocking(props,path,camera,V3(y=1f)).any { "走位" in it }
        assertFalse(blocked(listOf(person,portal,wall)))
        assertTrue(blocked(listOf(person,portal,wall,mesh(4,"box(.9,.5,.1)",V3(z=.28f)))))
    }

    @Test fun closeLeaningPoseFacesTargetWithoutOscillation() {
        val person = stock(1,Asset.STOOP,V3(x=1.15f),-85f)
        val target = mesh(2,"box(.2,.4,.2)",V3(z=.45f))
        val links = listOf(BlockingIntent("facing",1,2))
        val shot = solveBlocking(listOf(person,target),links,camera,V3(y=.5f))
        assertFalse(shot.warnings.toString(),shot.warnings.any { "朝向" in it })
        assertTrue(shot.props[0].rotation.y in -85f..-35f)
    }

    @Test fun clearWalkwayWithoutChangingIntentionalCoverOrNamedTargets() {
        val start = stock(1,Asset.STANDOFF,V3(z=2f))
        val exit = mesh(2,"box(1,2,.1)",V3(z=-2f))
        val case = mesh(3,"box(.4,.55,.6)")
        val path = BlockingIntent("path",1,2)
        val room = V3(6f,3f,7f)
        fun solve(obstacle:Prop, links:List<BlockingIntent>, width:Float=6f) =
            solveBlocking(listOf(start,exit,obstacle),links,camera,V3(y=1f),setOf(3),room.copy(x=width))
        val result = solve(case,listOf(path))
        assertTrue(result.warnings.toString(),result.warnings.none { "走位" in it })
        assertTrue(kotlin.math.abs(result.props.last().position.x) > .5f)
        assertEquals(listOf(start,exit),result.props.take(2))
        assertEquals(case,solve(case,listOf(path),.8f).props.last())
        val curtain = mesh(3,"box(.4,2,.6)")
        assertEquals(curtain,solve(curtain,listOf(path,BlockingIntent("hidden",1,2))).props.last())
        assertEquals(curtain,solve(curtain,listOf(path,BlockingIntent("facing",1,3))).props.last())
        val framed = solve(curtain,listOf(path,BlockingIntent("frame",1,3)))
        assertTrue(framed.warnings.toString(),framed.warnings.none { "走位" in it || "同框" in it })
    }

    @Test fun noticeThinBarrierBetweenOldSamplingHeights() {
        val props = listOf(stock(1,Asset.STANDOFF,V3(z=2f)),mesh(2,"box(1,2,.1)",V3(z=-2f)),
            mesh(3,"box(2,.1,.1)",V3(y=.38f)))
        val issues = inspectBlocking(props,listOf(BlockingIntent("path",1,2)),camera,V3(y=1f))
        assertTrue(issues.any { "走位" in it })
    }

    private fun mesh(id: Int, code: String, position: V3 = V3(), yaw: Float = 0f) =
        Prop(id, CodeCadEngine.compileToModel("物件$id", code).first, position, V3(y = yaw))

    private val camera = CameraSetup(Camera(V3(0f, 1.5f, 7f)))

    @Test fun cameraCanStepInsideSideWallsToSeePastActor() {
        val table = mesh(0, "box(1.6,.8,.4)", V3(z = -.8f))
        val actor = stock(1, Asset.STANDOFF, V3(z = -.245f), yaw = 180f)
        val walls = listOf(-3f, 3f).mapIndexed { i, x ->
            mesh(i + 2, "box(.14,3.2,5)", V3(x, 0f, -.75f)).copy(buildRole = BuildRole.SHELL)
        }
        val props = listOf(table, actor) + walls
        val target = propBounds(table).center
        val initial = CameraSetup(Camera.aimed(V3(1.6f, 1.85f, 4.4f), target), 35)
        assertTrue(inspectBlocking(props, emptyList(), initial, target).any { "主目标" in it })
        val result = solveBlocking(props, emptyList(), initial, target)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertTrue("Keep the room behind the subject", result.camera.camera.position.z > target.z)
        val head = propBounds(actor).center.copy(y = propBounds(actor).max.y)
        assertFalse(inspectBlocking(props, emptyList(), result.camera, head).any { "主目标" in it })
    }

    @Test fun cameraFailureDoesNotInvalidateUnrelatedActorSightlines() {
        val props = listOf(stock(1, Asset.STANDOFF, V3(x = -2f)), stock(2, Asset.STANDOFF, V3(x = 2f)))
        val links = listOf(BlockingIntent("visible", 1, 2))
        val offScreen = V3(0f, 1f, 12f)
        assertTrue(inspectBlocking(props, links, camera, offScreen).any { "画外" in it })
        assertTrue(inspectRelations(props, links, camera, offScreen).single().isEmpty())
    }

    @Test fun seatedAndGlanceCompensateForAuthoredHeadTurn() {
        val seat = stock(1, Asset.SEATED, V3(0f, 0f, -2f))
        val door = mesh(2, "arch(2.1,2.69,.38,.25)", V3(z = 2f))
        val intents = listOf(BlockingIntent("facing", 1, 2), BlockingIntent("visible", 1, 2))
        for ((asset, expected) in listOf(Asset.SEATED to 18f, Asset.GLANCE to -63f)) {
            val original = listOf(seat.copy(model = Model.Stock(asset)), door)
            val result = solveBlocking(original, intents, camera, propBounds(door).center)
            assertTrue(result.warnings.toString(), result.warnings.isEmpty())
            assertEquals(expected, result.props.first().rotation.y, 2f)
            assertEquals(seat.position, result.props.first().position)
            assertEquals(door, result.props.last())
            assertTrue(inspectBlocking(original, intents, camera, propBounds(door).center).any { "朝向" in it })
        }
    }

    @Test fun realOpeningAllowsSightAndWalkButLowBarrierOnlyAllowsSight() {
        val a = stock(1, Asset.STANDOFF, V3(x = -2f))
        val b = stock(2, Asset.STANDOFF, V3(x = 2f))
        val intents = listOf(BlockingIntent("visible", 1, 2), BlockingIntent("path", 1, 2))
        val aim = V3(2f, 1f, 0f)
        val setup = CameraSetup(Camera.aimed(camera.camera.position, aim))
        fun check(door: Prop) = inspectBlocking(listOf(a, b, door), intents, setup, aim)
        assertTrue(check(mesh(3, "arch(2.1,2.69,.38,.25)", yaw = 90f)).isEmpty())
        assertTrue(check(stock(3, Asset.ARCH, V3(), 90f)).isEmpty())
        val low = check(mesh(3, "box(.2,.4,2)"))
        assertEquals(1, low.size)
        assertTrue(low.first().contains("走位"))
        val wall = mesh(3, "box(.2,2.3,2)")
        assertEquals(2, check(wall).size)
        assertTrue(inspectBlocking(listOf(a, b, wall), listOf(BlockingIntent("hidden", 1, 2, 3)), setup, aim).isEmpty())
    }

    @Test fun peekOnlyMovesObserverNearShelfEdgeAndReportsImpossibleCover() {
        val a = stock(1, Asset.STANDOFF, V3(x = .4f))
        val b = stock(2, Asset.STANDOFF, V3(.4f, 0f, 4f))
        val shelf = mesh(3, "box(1,2.1,.3)", V3(z = .8f))
        val intents = listOf(BlockingIntent("peek", 1, 2, 3))
        val aim = b.position + V3(y = 1.4f)
        val result = solveBlocking(listOf(a, b, shelf), intents, camera, aim)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertTrue(result.props[0].position.x in 0.5f..0.9f)
        assertEquals(listOf(b, shelf), result.props.drop(1))
        assertEquals(result.warnings, inspectBlocking(result.props, intents, result.camera, aim))
        val wall = mesh(3, "box(6,2.1,.3)", V3(z = .8f))
        val blocked = solveBlocking(listOf(a, b, wall), intents, camera, aim)
        assertTrue(blocked.warnings.any { "掩身" in it })
        assertEquals(a.position, blocked.props.first().position)
    }

    @Test fun cameraHonoursBothDeliberateOcclusionAndVisibility() {
        val person = stock(1, Asset.STANDOFF, V3())
        val barrier = mesh(2, "box(1.2,2.5,.3)", V3(z = 2f))
        val props = listOf(person, barrier)
        val target = V3(y = 1.4f)
        val hidden = listOf(BlockingIntent("occlude", 2, 1), BlockingIntent("hidden", -1, 1, 2))
        assertEquals(camera, solveBlocking(props, hidden, camera, target).camera)
        assertTrue(inspectBlocking(props, hidden, camera, target).isEmpty())
        val visible = listOf(BlockingIntent("visible", -1, 1))
        val result = solveBlocking(props, visible, camera, target)
        assertNotEquals(camera, result.camera)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals(props, result.props)
    }

    @Test fun multipleFramePairsAndInvalidReferences() {
        val cast = (-1..1).map { stock(it + 1, Asset.STANDOFF, V3(x = it * 2.6f)) }
        val initial = camera.copy(focal = 85)
        val requests = listOf(BlockingIntent("frame", 0, 1), BlockingIntent("frame", 1, 2))
        val target = V3(y = 1.3f)
        assertEquals(2, inspectBlocking(cast, requests, initial, target).size)
        val result = solveBlocking(cast, requests, initial, target)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals(24, result.camera.focal)
        assertEquals(cast, result.props)
        val invalid = listOf(BlockingIntent("path", 0, 99), BlockingIntent("peek", 1, 2))
        assertEquals(2, inspectBlocking(cast, invalid, camera, target).size)
    }

    @Test fun avoidsCameraInsideSolidAndDoesNotIgnoreContainingShell() {
        val wall = mesh(4, "box(2,3,2)", V3(z = 4f)).copy(buildRole = BuildRole.SHELL)
        val bad = CameraSetup(Camera(V3(0f, 1.5f, 4f)))
        val problems = inspectBlocking(listOf(wall), emptyList(), bad, V3(y = 1.4f))
        assertTrue(problems.any { "贴近" in it })
        val room = mesh(5, "mirror(\"z\") { translate(0,1.5,2) { box(6,3,.2) } }")
            .copy(buildRole = BuildRole.SHELL)
        val roomCenter = V3(y = 1.4f)
        assertTrue(inspectBlocking(listOf(room), emptyList(), camera, roomCenter).any { "遮挡" in it })
        val interior = CameraSetup(Camera(V3(0f, 1.5f, 1f)))
        assertTrue(inspectBlocking(listOf(room), emptyList(), interior, roomCenter).isEmpty())
    }

    @Test fun frameChecksTheActualExtentOfLargeObjects() {
        val sign = mesh(1, "box(5,2,.2)")
        val initial = camera.copy(focal = 85)
        val intents = listOf(BlockingIntent("frame", 1, 1))
        val target = propBounds(sign).center
        assertTrue(inspectBlocking(listOf(sign), intents, initial, target).any { "同框" in it })
        val result = solveBlocking(listOf(sign), intents, initial, target)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals(sign, result.props.single())
    }

    @Test fun turningSeatedActorBacksOffInsteadOfClippingTableAndCameraAvoidsForegroundClutter() {
        val table = mesh(1, "box(1.2,0.75,0.8)", V3(0f, 0f, 0f))
        // Initially seated facing +Z away from table (bounds in front of table, not overlapping);
        // facing door at -Z swings knees toward -Z and would overlap table without backoff.
        val seat = stock(2, Asset.SEATED, V3(0f, 0f, 0.72f), yaw = 0f)
        val door = mesh(3, "arch(2.1,2.69,.38,.25)", V3(0f, 0f, -3.5f))
        val intents = listOf(BlockingIntent("facing", 2, 3))
        val solved = solveBlocking(listOf(table, seat, door), intents, camera, V3(0f, 0.9f, 0f))
        assertTrue(solved.warnings.toString(), solved.warnings.isEmpty())
        assertFalse(
            "Rotated seated actor should back clear of table",
            propBounds(solved.props[0]).overlaps(propBounds(solved.props[1]), -.01f),
        )

        // Large foreground workbench blocking center/lower frame of actor at origin
        val actor = stock(1, Asset.STANDOFF, V3(0f, 0f, -1f))
        val bench = mesh(2, "box(2.2,1.6,0.9)", V3(0f, 0f, 2.2f))
        val initial = CameraSetup(Camera.aimed(V3(0f, 1.3f, 5.5f), V3(0f, 1.3f, -1f)), 35)
        val cleared = solveBlocking(listOf(actor, bench), emptyList(), initial, V3(0f, 1.5f, -1f))
        assertNotEquals(initial, cleared.camera)
    }

    @Test fun actorUnderHollowCoverDoesNotBlockCameraVisibilityOrFramingOfCover() {
        val pergola = mesh(1, """
            mirror("x") { mirror("z") { translate(1.2, 1.4, 1.2) { box(0.2, 2.8, 0.2) } } }
            translate(0, 2.75, 0) { box(2.8, 0.16, 2.8) }
        """.trimIndent(), V3(0f, 0f, -1f))
        val actor = stock(2, Asset.STANDOFF, V3(0f, 0f, -1f))
        val cam = CameraSetup(Camera.aimed(V3(0f, 1.7f, 6.0f), V3(0f, 1.4f, -1f)), 24)
        val intents = listOf(
            BlockingIntent("under", 2, 1),
            BlockingIntent("visible", -1, 1),
            BlockingIntent("frame", 2, 1),
        )
        val solved = solveBlocking(listOf(pergola, actor), intents, cam, V3(0f, 1.4f, -1f))
        assertTrue(solved.warnings.toString(), solved.warnings.isEmpty())
        val separate = inspectRelations(solved.props, intents, solved.camera, propBounds(pergola).center)
        assertTrue(separate.toString(),separate.all { it.isEmpty() })
        val opaque = mesh(3, "box(4,3,.1)", V3(z=2f))
        assertTrue(inspectRelations(solved.props + opaque,intents,solved.camera,propBounds(pergola).center)
            .last().isNotEmpty())

        // Even when actor torso intersects camera -> cover geometric center ray (focus), under context keeps probe clear.
        val stall = mesh(1, """
            mirror("x") { mirror("z") { translate(1.4, 1.25, 0.9) { box(0.08, 2.5, 0.08) } } }
            translate(0, 1.25, -0.75) { box(2.8, 0.10, 0.3) }
            translate(0, 2.48, 0) { box(3.0, 0.10, 2.0) }
        """.trimIndent(), V3(0f, 0f, -1.2f))
        val vendor = stock(2, Asset.REACH, V3(0f, 0f, -1.1f))
        val stallCam = CameraSetup(Camera.aimed(V3(0f, 1.4f, 6.2f), V3(0f, 1.2f, -1.2f)), 24)
        val stallIntents = listOf(
            BlockingIntent("under", 2, 1),
            BlockingIntent("visible", -1, 1),
            BlockingIntent("frame", 2, 1),
        )
        val stallChecked = inspectRelations(listOf(stall, vendor), stallIntents, stallCam, propBounds(stall).center)
        assertTrue(stallChecked.toString(), stallChecked.all { it.isEmpty() })
    }

    @Test fun unblockActorsClearsPierSightlinesAndProbesWideRiverSurfaces() {
        val river = mesh(0, "translate(0, 0.008, 0) { box(13.0, 0.015, 6.4) }", V3(0f, 0f, -3.2f))
        val pier = mesh(1, "translate(0, 0.55, 0) { box(1.2, 1.1, 4.6) }", V3(0f, 0f, -3.6f))
        val boat = mesh(2, "translate(0, 0.25, 0) { box(1.2, 0.5, 2.4) }", V3(2.3f, 0f, -1.6f))
        val sitter = stock(3, Asset.SEATED, V3(-2.4f, 0.015f, -1.45f), yaw = 90f)
        val riverOnly = listOf(BlockingIntent("facing", 3, 0), BlockingIntent("visible", 3, 0))
        val riverSolved = solveBlocking(
            listOf(river, pier, boat, sitter), riverOnly,
            CameraSetup(Camera.aimed(V3(4.5f, 2.2f, 5.2f), V3(0f, 0.8f, -1.5f)), 24),
            V3(0f, 0.8f, -1.5f),
        )
        assertTrue(riverSolved.warnings.toString(), riverSolved.warnings.isEmpty())

        val pierWithBoat = listOf(
            BlockingIntent("facing", 3, 2),
            BlockingIntent("visible", 3, 2),
            BlockingIntent("visible", 3, 0),
        )
        val fullSolved = solveBlocking(
            listOf(river, pier, boat, sitter), pierWithBoat,
            CameraSetup(Camera.aimed(V3(4.5f, 2.2f, 5.2f), V3(0f, 0.8f, -1.5f)), 24),
            V3(0f, 0.8f, -1.5f),
        )
        assertTrue(fullSolved.warnings.toString(), fullSolved.warnings.isEmpty())

        // Seated actor on a low 0.20m cabin porch lip may step down to ground y=0 to clear an obstructed sightline.
        val porch = mesh(4, "translate(0, 0.10, 0) { box(2.4, 0.20, 2.0) }", V3(-2.4f, 0f, -2.1f))
        val wallObstacle = mesh(5, "translate(0, 0.80, 0) { box(0.3, 1.6, 1.8) }", V3(-0.9f, 0f, -1.3f))
        val porchSitter = stock(6, Asset.SEATED, V3(-2.1f, 0.20f, -1.3f), yaw = 90f)
        val boatTarget = mesh(7, "translate(0, 0.30, 0) { box(1.2, 0.6, 2.4) }", V3(2.2f, 0f, -1.3f))
        val porchSolved = solveBlocking(
            listOf(porch, wallObstacle, porchSitter, boatTarget),
            listOf(BlockingIntent("facing", 6, 7), BlockingIntent("visible", 6, 7)),
            CameraSetup(Camera.aimed(V3(4.5f, 2.2f, 5.2f), V3(0f, 0.8f, -1.3f)), 24),
            V3(0f, 0.8f, -1.3f),
        )
        assertTrue(porchSolved.warnings.toString(), porchSolved.warnings.isEmpty())

        // High 1.2m balcony must keep actor elevated rather than dropping them off the ledge.
        val balcony = mesh(8, "translate(0, 0.60, 0) { box(1.8, 1.20, 1.8) }", V3(-2.1f, 0f, -1.3f))
        val highActor = stock(9, Asset.SEATED, V3(-2.1f, 1.20f, -1.3f), yaw = 90f)
        val wallBlock = mesh(10, "translate(0, 1.20, 0) { box(0.3, 2.4, 1.8) }", V3(-0.4f, 0f, -1.3f))
        val highSolved = solveBlocking(
            listOf(balcony, highActor, wallBlock, boatTarget),
            listOf(BlockingIntent("facing", 9, 7), BlockingIntent("visible", 9, 7)),
            CameraSetup(Camera.aimed(V3(4.5f, 2.2f, 5.2f), V3(0f, 0.8f, -1.3f)), 24),
            V3(0f, 0.8f, -1.3f),
        )
        val solvedHighActor = highSolved.props.first { it.id == 9 }
        assertTrue(solvedHighActor.position.y >= 1.15f)
    }

    @Test fun stoopActorBesideLargeCarSatisfiesFacingAndBehind() {
        val car = mesh(1, "translate(0, 0.70, 0) { box(4.2, 1.4, 1.8) }", V3(0.4f, 0f, -0.4f))
        val master = stock(0, Asset.STOOP, V3(-1.81f, 0f, 0.81f), yaw = 90f)
        val toolwall = mesh(2, "translate(0, 0.9, 0) { box(3.2, 1.8, 0.12) }", V3(-4.29f, 0.9f, 0.6f), yaw = 90f)
        val intents = listOf(
            BlockingIntent("facing", 0, 1),
            BlockingIntent("visible", 0, 1),
            BlockingIntent("behind", 2, 0),
        )
        val solved = solveBlocking(
            listOf(master, car, toolwall), intents,
            CameraSetup(Camera.aimed(V3(3.2f, 1.8f, 5.6f), V3(-0.6f, 0.9f, 0.2f)), 35),
            V3(0.4f, 0.7f, -0.4f), room = V3(9f, 3.6f, 8f),
        )
        assertTrue(solved.warnings.toString(), solved.warnings.none { "朝向" in it || "背后" in it })

        // Even when an actor is constrained or angled <= 45deg directly at a wheel well of a 4.2m car,
        // horizontal gaze-ray hitting the car bounds satisfies facing.
        val wheelViewer = stock(0, Asset.STOOP, V3(-2.45f, 0f, 0.15f), yaw = 90f)
        val wheelWarns = inspectBlocking(
            listOf(wheelViewer, car), listOf(BlockingIntent("facing", 0, 1)),
            CameraSetup(Camera.aimed(V3(3.2f, 1.8f, 5.6f), V3(-0.6f, 0.9f, 0.2f)), 35),
            V3(0.4f, 0.7f, -0.4f),
        )
        assertTrue(wheelWarns.toString(), wheelWarns.none { "朝向" in it })
    }

    @Test fun vendorUnderStallNudgesToSeeLowOutsideStoolWhileStayingCovered() {
        val stall = mesh(1, """
            mirror("x") { mirror("z") { translate(1.42, 1.09, 0.92) { box(0.09, 2.18, 0.09) } } }
            translate(0, 2.30, 0) { box(3.24, 0.20, 2.24) }
            translate(0, 0.81, 0.78) { box(2.60, 0.08, 0.62) }
            translate(-1.18, 0.405, 0.78) { box(0.08, 0.81, 0.54) }
            translate(1.18, 0.405, 0.78) { box(0.08, 0.81, 0.54) }
        """.trimIndent(), V3(0f, 0f, -0.6f))
        val vendor = stock(0, Asset.STANDOFF, V3(0f, 0f, -0.6f))
        val stool = mesh(2, "translate(0, 0.19, 0) { box(0.36, 0.38, 0.36) }", V3(1.6f, 0f, 1.2f))
        val intents = listOf(
            BlockingIntent("under", 0, 1),
            BlockingIntent("facing", 0, 2),
            BlockingIntent("visible", 0, 2),
        )
        val solved = solveBlocking(
            listOf(vendor, stall, stool), intents,
            CameraSetup(Camera.aimed(V3(3.2f, 1.7f, 5.2f), V3(0.4f, 1.1f, -0.4f)), 35),
            V3(0f, 1.1f, -0.6f),
        )
        assertTrue(solved.warnings.toString(), solved.warnings.isEmpty())
    }

    @Test fun solveBlockingKeepsBehindToolwallInFrameWhenInitial35mmCropsItOut() {
        val car = mesh(1, "translate(0, 0.70, 0) { box(4.2, 1.4, 1.8) }", V3(0.4f, 0f, -0.6f))
        val master = stock(0, Asset.STOOP, V3(-2.1f, 0f, -0.6f), yaw = 90f)
        // Toolwall on right (+X) wall near the camera plane, cropped out at initial 35mm tight aim on car
        val toolwall = mesh(2, "translate(0, 0.9, 0) { box(2.4, 1.8, 0.12) }", V3(-4.35f, 0.8f, 1.2f), yaw = 90f)
        val intents = listOf(
            BlockingIntent("facing", 0, 1),
            BlockingIntent("visible", 0, 1),
            BlockingIntent("behind", 2, 0),
        )
        // Initial 35mm camera aims tightly at car right (+X), clipping toolwall on the far left (-X)
        val initial = CameraSetup(Camera.aimed(V3(2.8f, 1.7f, 3.8f), V3(1.1f, 0.7f, -0.8f)), 35)
        val solved = solveBlocking(
            listOf(master, car, toolwall), intents, initial,
            V3(1.1f, 0.7f, -0.8f), room = V3(9f, 3.6f, 8f),
        )
        val b = propBounds(toolwall)
        val cam = solved.camera.camera
        val m = Mat4.rotateEulerDeg(cam.pitch, cam.yaw, cam.roll).m
        var inFrame = 0
        for (x in listOf(b.min.x, b.max.x)) for (y in listOf(b.min.y, b.max.y)) for (z in listOf(b.min.z, b.max.z)) {
            val d = V3(x, y, z) + cam.position * -1f
            val localX = d.x * m[0] + d.y * m[1] + d.z * m[2]
            val localY = d.x * m[4] + d.y * m[5] + d.z * m[6]
            val depth = -(d.x * m[8] + d.y * m[9] + d.z * m[10])
            val half = depth * 18f / solved.camera.focal
            if (depth > 0.2f && kotlin.math.abs(localX / half) <= 0.96f && kotlin.math.abs(localY / (half * 9f / 16f)) <= 0.94f) {
                inFrame++
            }
        }
        assertTrue("Expected behind toolwall in frame after camera solve, got inFrame=$inFrame at ${solved.camera}", inFrame >= 2)
    }

    @Test fun indoorCameraAvoidsCutawayWallEdgeAndCeilingSurveillanceAngle() {
        val room = V3(10f, 4.2f, 8f)
        val car = mesh(1, "translate(0, 0.70, 0) { box(4.2, 1.4, 1.8) }", V3(-0.2f, 0f, -1.0f))
        val master = stock(0, Asset.STOOP, V3(2.8f, 0f, -0.5f), yaw = -90f)
        val toolwall = mesh(2, "translate(0, 1.1, 0) { box(3.2, 2.0, 0.14) }", V3(4.85f, 0f, -1.0f), yaw = -90f)
        val intents = listOf(
            BlockingIntent("facing", 0, 1),
            BlockingIntent("visible", 0, 1),
            BlockingIntent("behind", 2, 0),
            BlockingIntent("frame", 0, 2),
        )
        // High exterior 24mm surveillance preset that exposes the +Z cutaway front edge of the right wall
        val cutawayPreset = CameraSetup(Camera.aimed(V3(3.63f, 2.92f, 6.29f), V3(0f, 1.0f, -1.0f)), 24)
        val solved = solveBlocking(
            listOf(master, car, toolwall), intents, cutawayPreset,
            V3(-0.2f, 0.7f, -1.0f), room = room,
        )
        assertTrue(solved.warnings.toString(), solved.warnings.isEmpty())
        val cam = solved.camera.camera
        assertTrue("Expected eye-level indoor camera, got y=${cam.position.y}", cam.position.y <= 2.25f)
        assertTrue("Expected non-steep pitch, got ${cam.pitch}", cam.pitch >= -15f)

        val maxZ = -0.75f + room.z * 0.5f
        val halfW = room.x * 0.5f
        val m = Mat4.rotateEulerDeg(cam.pitch, cam.yaw, cam.roll).m
        val exposesEdge = listOf(-halfW, halfW).any { ex ->
            listOf(0.4f, 1.4f, 2.4f).any { ey ->
                val d = V3(ex, ey, maxZ) + cam.position * -1f
                val lx = d.x * m[0] + d.y * m[1] + d.z * m[2]
                val ly = d.x * m[4] + d.y * m[5] + d.z * m[6]
                val depth = -(d.x * m[8] + d.y * m[9] + d.z * m[10])
                val half = depth * 18f / solved.camera.focal
                depth >= 0.05f && kotlin.math.abs(lx / half) <= 1.0f && kotlin.math.abs(ly / (half * 9f / 16f)) <= 1.0f
            }
        }
        assertFalse("Solved indoor camera must not expose cutaway front wall edge: ${solved.camera}", exposesEdge)
    }

    @Test fun asymmetricIndoorFramingStaysInsideRoomWithoutCutaway() {
        val room = V3(10f, 4.2f, 8f)
        val mechanic = stock(0, Asset.STOOP, V3(-1.49f, 0.12f, 1.36f), yaw = 130f)
        val car = mesh(1, "translate(0, 0.65, 0) { box(4.45, 1.30, 2.00) }", V3(0.6f, 0.12f, -0.4f))
        val toolwall = mesh(2, "translate(0, 1.80, 0) { box(0.24, 3.60, 3.07) }", V3(-4.75f, 0.20f, -0.75f))
        val shell = listOf(
            mesh(3, "translate(0, 2.10, 0) { box(10, 4.2, 0.16) }", V3(0f, 0f, -4.75f)).copy(buildRole = BuildRole.SHELL),
            mesh(4, "translate(0, 2.10, 0) { box(8, 4.2, 0.16) }", V3(-5f, 0f, -0.75f), yaw = 90f).copy(buildRole = BuildRole.SHELL),
            mesh(5, "translate(0, 2.10, 0) { box(8, 4.2, 0.16) }", V3(5f, 0f, -0.75f), yaw = -90f).copy(buildRole = BuildRole.SHELL),
        )
        val intents = listOf(
            BlockingIntent("facing", 0, 1),
            BlockingIntent("visible", -1, 0),
            BlockingIntent("visible", -1, 1),
            BlockingIntent("visible", -1, 2),
            BlockingIntent("frame", 0, 1),
            BlockingIntent("frame", 0, 2),
            BlockingIntent("behind", 2, 0),
        )
        val initial = CameraSetup(Camera.aimed(V3(2.2f, 1.7f, 5.6f), V3(-0.6f, 1.0f, -0.4f)), 35)
        val solved = solveBlocking(
            listOf(mechanic, car, toolwall) + shell, intents, initial,
            propBounds(mechanic).center, room = room,
        )
        assertTrue(solved.warnings.toString(), solved.warnings.isEmpty())
        val cam = solved.camera.camera
        val maxZ = studioDeck.center.z + room.z * 0.5f
        assertTrue("Expected indoor camera inside room z <= $maxZ, got ${solved.camera}", cam.position.z <= maxZ)
        assertTrue("Expected eye-level height y <= 2.20, got ${cam.position.y}", cam.position.y <= 2.20f)
        assertTrue("Expected non-steep pitch >= -15, got ${cam.pitch}", cam.pitch >= -15f)
    }
}
