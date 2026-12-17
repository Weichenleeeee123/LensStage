package com.lensstage.app.content

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.boardId
import com.lensstage.app.DESK_ID
import com.lensstage.app.TABLE_ID
import com.lensstage.app.audio.SoundCue
import com.lensstage.app.audio.StudioAudio
import com.lensstage.app.domain.controlsInSight
import com.lensstage.app.domain.TableAlignment
import com.lensstage.app.domain.FloorDragAnchor
import com.lensstage.app.domain.FramingMode
import com.lensstage.app.domain.GestureDeltaFilter
import com.lensstage.app.domain.PropGestureTarget
import com.lensstage.app.domain.StageDragInput
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.StageTravelClock
import com.lensstage.app.domain.STAGE_TRAVEL_NANOS
import com.lensstage.app.domain.TABLE_DRAG_RESPONSE
import com.lensstage.app.domain.tableRayDelta
import com.lensstage.app.domain.stageTravelProgress
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.gestureYawDelta
import com.lensstage.app.domain.mrTableCameraPosition
import com.lensstage.app.ui.HapticStep
import com.lensstage.app.render.FilmSetRenderer
import com.lensstage.app.render.MONITOR_OFFSET_X
import com.lensstage.app.render.studioFloorCache
import com.lensstage.app.platform.StudioKeys
import com.lensstage.app.platform.FramingTracking
import com.lensstage.app.platform.FramingPose
import com.lensstage.app.platform.StudioHudFollow
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.Space
import com.lensstage.app.ui.Control
import com.lensstage.app.ui.ControlTier
import com.lensstage.app.ui.DropIn
import com.lensstage.app.ui.GlassMint
import com.lensstage.app.ui.PulsingDot
import com.lensstage.app.ui.StudioBar
import com.lensstage.app.ui.StudioShotReveal
import com.lensstage.app.ui.glassPanel
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.resource.ResourceLoadingException
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.SpatialDragValue
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.data.InteractionKind
import com.pico.spatial.ui.foundation.gesture.data.InputDevicePose
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialRotateGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialScaleGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.LocalHandControllerHaptic
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

private val SpatialDragValue.untrackedPointer: Boolean
    get() = interactionKind == InteractionKind.Pointer && inputDevicePose == InputDevicePose.identity()

private const val STUDIO_BAR_HEIGHT = -.35f
private const val STUDIO_BAR_DEPTH = -1.18f

@Composable
fun HomeStage(studio: Boolean) {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val candidate by store.tablePreview.collectAsState()
    val preview = candidate?.takeIf { !studio && it.appliesTo(state) }
    val displayed = preview?.scene ?: state
    val displayedStyle by rememberUpdatedState(displayed.style)
    val navigator = LocalSpatialNavigator.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val lengths = LocalPhysicalLengthConverter.current
    val haptic = LocalHandControllerHaptic.current
    val batch by FilmProduction.batchWork.collectAsState()
    val videoWork by FilmProduction.videoWork.collectAsState()
    val endWork by FilmProduction.endStillWork.collectAsState()
    var lastPlacementCue by remember { mutableLongStateOf(0L) }

    fun finishGesture() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPlacementCue < 160L) return
        lastPlacementCue = now
        if (store.state.value.buildSoundEnabled) StudioAudio.play(context, SoundCue.PROP_SETTLE)
        runCatching { haptic.feedback(HapticStep, HandController.Right) }
    }
    var renderer by remember { mutableStateOf<FilmSetRenderer?>(null) }
    var osdEntity by remember { mutableStateOf<Entity?>(null) }
    var barEntity by remember { mutableStateOf<Entity?>(null) }
    var storyboardEntity by remember { mutableStateOf<Entity?>(null) }
    var studioHud by remember { mutableStateOf(false) }
    val entryShot = remember { state.board.maxOfOrNull { it.number } ?: 0 }
    var reviewId by remember { mutableStateOf<String?>(null) }
    val latestExposure = if (studio) state.latestStudioExposure(entryShot, null) else null
    val showReveal = studioHud && latestExposure != null && reviewId == latestExposure.id
    var returnToReview by remember { mutableStateOf(false) }

    fun showStudioHud(visible: Boolean) {
        studioHud = visible
        val snapshot = store.state.value
        barEntity?.enabled = visible
        osdEntity?.enabled = visible && snapshot.monitorVisible && snapshot.recording
        storyboardEntity?.enabled = visible && showReveal
        renderer?.showHud(visible, snapshot)
    }
    var returning by remember { mutableStateOf(false) }
    var studioReady by remember { mutableStateOf(false) }
    val tracking = remember { FramingTracking() }
    suspend fun prepareStyle(scene: FilmSetRenderer, style: Style) {
        try {
            scene.prepareStyle(style)
        } catch (error: ResourceLoadingException) {
            Log.w("LensStageAtmosphere", "Could not prepare ${style.folder} textures", error)
        }
    }
    LaunchedEffect(renderer) {
        val scene = renderer ?: return@LaunchedEffect
        if (!studio) studioFloorCache.prewarm(store.state.value.style)
        snapshotFlow { displayedStyle }.collect { prepareStyle(scene, it) }
    }
    DisposableEffect(studio, studioReady) {
        val controller = if (studio && studioReady) tracking.startControllerInput() else null
        onDispose { controller?.close() }
    }
    LaunchedEffect(studio, studioReady, renderer) {
        val scene = renderer ?: return@LaunchedEffect
        if (!studio || !studioReady) return@LaunchedEffect
        val hud = StudioHudFollow()
        fun placeAttachment(entity: Entity?, pose: FramingPose) {
            entity?.components?.get<TransformComponent>()?.apply {
                setPosition(Vector3(pose.position.x, pose.position.y, pose.position.z))
                setEulerAngles(EulerAngles(pose.pitch, pose.yaw, pose.roll))
            }
        }
        tracking.follow { head, elapsed ->
            val walking = StudioKeys.advance(elapsed)
            val previous = store.state.value
            scene.frameStudioOrigin(previous, store.liveStudioOrigin(previous))
            scene.faceStudioBeams(head)
            val headMount = head?.let(scene::deviceInStudio)
            val body = hud.advance(headMount, elapsed)
            scene.placeOutline(head)
            barEntity?.let { bar ->
                val visible = studioHud && controlsInSight(!previous.viewfinderVisible && !previous.recording,
                    headMount?.pitch, bar.selfEnabled)
                if (bar.selfEnabled != visible) bar.enabled = visible
            }
            val optics = if (previous.framingMode == FramingMode.FOLLOW) head?.let(scene::cameraInSet) else null
            val opticalCamera = store.applyTrackedFraming(optics)
            scene.frameStudioCamera(opticalCamera)
            if (!walking) store.commitStudioWalk()
            store.updateStudioAxisWarning()
            val side = if (previous.monitorRight) -1f else 1f
            if (previous.monitorVisible) {
                val x = side * (MONITOR_OFFSET_X - previous.monitorAcross * .10f)
                val y = -.04f + previous.monitorLift * .10f
                val toe = -Math.toDegrees(kotlin.math.atan2(x, 1.62f).toDouble()).toFloat()
                scene.placeMonitor(body.bodyOffset(x, y, -1.62f, toe))
                placeAttachment(osdEntity, body.bodyOffset(x, y + .25f, -1.61f, toe))
            }
            placeAttachment(barEntity, body.bodyOffset(0f, STUDIO_BAR_HEIGHT, STUDIO_BAR_DEPTH))
            placeAttachment(storyboardEntity, body.bodyOffset(0f, -.02f, -1.19f))
            scene.captureFinder()
        }
    }
    val captureMrPip = !studio && displayed.captureMrPip
    LaunchedEffect(renderer, captureMrPip) {
        val scene = renderer ?: return@LaunchedEffect
        if (!captureMrPip) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { }
            scene.captureFinder()
        }
    }
    var cueGeneration by remember { mutableStateOf<Int?>(null) }
    val ownsBuild = preview == null && (state.space == Space.STUDIO) == studio
    LaunchedEffect(renderer, preview, state.construction?.generation, ownsBuild) {
        val scene = renderer ?: return@LaunchedEffect
        if (preview != null) {
            val frame = preview.scene
            val animation = frame.construction
            scene.sync(frame)
            if (animation != null && preview.finished) {
                scene.advanceConstruction(frame, animation.duration)
            } else if (animation != null) {
                if (frame.buildSoundEnabled) StudioAudio.play(context, SoundCue.BUILD_RISE, scene.root)
                val start = withFrameNanos { it }
                while (isActive) {
                    val elapsed = (withFrameNanos { it } - start) * 1e-9f
                    if (store.tablePreview.value !== preview || !preview.appliesTo(store.state.value)) return@LaunchedEffect
                    scene.advanceConstruction(frame, elapsed)
                    if (elapsed >= animation.duration) break
                }
            }
            preview.finishGrowth()
            return@LaunchedEffect
        }
        val current = store.state.value
        val build = current.construction
        if (build == null) {
            if (cueGeneration != null) {
                scene.sync(current)
                if (current.buildSoundEnabled) StudioAudio.play(context, SoundCue.BUILD_LAND, scene.root)
                Log.i("LensStageBuild", "Finished generation=$cueGeneration")
                cueGeneration = null
            }
            return@LaunchedEffect
        }
        if (!ownsBuild) return@LaunchedEffect
        scene.sync(current)
        if (cueGeneration != build.generation) {
            cueGeneration = build.generation
            if (current.buildSoundEnabled) StudioAudio.play(context, SoundCue.BUILD_RISE, scene.root)
        }
        val origin = withFrameNanos { it } - (build.elapsed * 1e9).toLong()
        Log.i("LensStageBuild", "Start generation=${build.generation} fullSet=${build.fullSet} duration=${build.duration}")
        while (isActive) {
            val elapsed = (withFrameNanos { it } - origin) * 1e-9f
            val snapshot = store.state.value
            if (snapshot.construction?.generation != build.generation) break
            // Drive the ECS graph directly so scale updates do not depend on a Compose recomposition.
            scene.advanceConstruction(snapshot, elapsed)
            if (elapsed >= build.duration) break
        }
        store.advanceConstruction(build.generation, build.duration)
    }
    LaunchedEffect(renderer, state.adjustment, ownsBuild) {
        val scene = renderer ?: return@LaunchedEffect
        val adjustment = state.adjustment ?: return@LaunchedEffect
        if (!ownsBuild) return@LaunchedEffect
        scene.sync(store.state.value)
        val start = withFrameNanos { it }
        while (isActive) {
            val progress = ((withFrameNanos { it } - start) / 240_000_000f).coerceIn(0f, 1f)
            val snapshot = store.state.value
            if (snapshot.adjustment !== adjustment) break
            scene.advanceSceneAdjustment(snapshot, progress)
            if (progress >= 1f) break
        }
        store.finishSceneAdjustment(adjustment)
    }
    DisposableEffect(Unit) {
        onDispose {
            renderer?.close()
            if (studio) {
                com.lensstage.app.state.MotionRecorder.cancel()
                store.stage(false)
            }
        }
    }
    var displayedFlash by remember { mutableLongStateOf(state.flashSeq) }
    LaunchedEffect(studio, state.flashSeq) {
        if (!studio || state.flashSeq == displayedFlash) return@LaunchedEffect
        val target = renderer ?: return@LaunchedEffect
        displayedFlash = state.flashSeq
        val start = System.nanoTime()
        target.setFlash(.85f)
        try {
            do {
                val age = ((withFrameNanos { it } - start) / 120_000_000f).coerceAtLeast(0f)
                val tail = (1f - age).coerceAtLeast(0f)
                target.setFlash(.85f * tail * tail)
            } while (age < 1f)
        } finally {
            target.setFlash(0f)
        }
    }
    var aligning by remember { mutableStateOf(false) }
    var handledRecenter by remember { mutableLongStateOf(state.recenterSeq) }
    LaunchedEffect(state.recenterSeq) {
        if (studio || state.space != Space.TABLE || state.recenterSeq == handledRecenter) return@LaunchedEffect
        val wallId = boardId(0)
        val reopenWall = navigator.minimizeWindowContainer(wallId, tag = "wall")
        navigator.closeWindowContainer(DESK_ID, tag = "controls")
        if (reopenWall) navigator.closeWindowContainer(wallId, tag = "wall")
        // Close and open on different frames: SpaceOS can coalesce operations on the same tag.
        delay(250)
        if (store.state.value.space == Space.TABLE) {
            navigator.openWindowContainer(DESK_ID, tag = "controls")
            if (reopenWall) navigator.openWindowContainer(wallId, tag = "wall")
        }
        handledRecenter = state.recenterSeq
    }
    LaunchedEffect(renderer, returning) {
        val scene = renderer ?: return@LaunchedEffect
        if (!studio) {
            navigator.openWindowContainer(DESK_ID, tag = "controls")
            return@LaunchedEffect
        }

        store.finishConstruction()
        store.finishSceneAdjustment()
        showStudioHud(false)
        val warmupStart = System.nanoTime()
        if (returning) {
            scene.showTravelFrame(store.state.value, 1f)
        } else {
            store.stage(true)
            prepareStyle(scene, store.state.value.style)
            StudioAudio.warmup(context)
            // Commit the matched miniature before minimizing the MR window.
            withFrameNanos { }
            scene.alignToTable(store.state.value)
            repeat(2) { withFrameNanos { } }
            navigator.minimizeWindowContainer(TABLE_ID)
            navigator.minimizeWindowContainer(DESK_ID)
            navigator.minimizeWindowContainer(boardId(0))
        }
        StudioAudio.play(context, SoundCue.DROP_IN, scene.root)
        // Submit the handoff work before timing the first visible motion.
        withFrameNanos { }
        val snapshot = store.state.value
        val clock = StageTravelClock()
        val deltas = LongArray(160)
        var frames = 0
        var maxSubmit = 0L
        val start = withFrameNanos { it }
        var tick = start
        scene.showTravelFrame(snapshot, stageTravelProgress(0, returning))
        while (isActive && clock.elapsedNanos < STAGE_TRAVEL_NANOS) {
            val now = withFrameNanos { it }
            val delta = now - tick
            if (frames < deltas.size) deltas[frames] = delta
            frames++
            tick = now
            clock.advance(delta)
            val submitStart = System.nanoTime()
            scene.showTravelFrame(snapshot, stageTravelProgress(clock.elapsedNanos, returning))
            maxSubmit = maxOf(maxSubmit, System.nanoTime() - submitStart)
        }
        Log.i("LensStageTravel", "Settled returning=$returning elapsedMs=${(tick - start) / 1_000_000} " +
            "animationMs=${clock.elapsedNanos / 1_000_000} frames=${frames + 1} maxSubmitMs=${maxSubmit / 1e6f} " +
            "warmupMs=${(System.nanoTime() - warmupStart - (tick - start)) / 1_000_000} " +
            "dtMs=${(0 until minOf(frames, deltas.size)).joinToString(",") { (deltas[it] / 1_000_000).toString() }}")
        if (returning) {
            navigator.restoreWindowContainer(TABLE_ID)
            navigator.restoreWindowContainer(DESK_ID)
            if (returnToReview && store.state.value.board.isNotEmpty()) {
                val id = boardId(0)
                if (!navigator.restoreWindowContainer(id, tag = "wall")) navigator.openWindowContainer(id, tag = "wall")
            }
            withFrameNanos { }
            navigator.closeStage()
        } else {
            store.markStudioReady(true)
            studioReady = true
            showStudioHud(true)
            var frame = tick
            while (isActive) {
                val now = withFrameNanos { it }
                val dt = (now-frame)*1e-9f
                val shot = store.state.value.shot
                store.advanceShot(dt)
                store.advanceMotionPlayback(dt)
                if (shot != null && store.state.value.shot == null)
                    Log.i("LensStage", "Completed $shot camera=${store.state.value.camera}")
                frame = now
            }
        }
    }
    LaunchedEffect(studio, state.space, state.activeMotionPlayback?.shotId) {
        if (studio || state.space != Space.TABLE || state.activeMotionPlayback == null) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (isActive && store.state.value.activeMotionPlayback != null) {
            val frame = withFrameNanos { it }
            store.advanceMotionPlayback((frame - previous) * 1e-9f)
            previous = frame
        }
    }
    val canManipulate = preview == null && (!studio || studioReady)
    val hitProps = TargetEntity.any { it.getName().startsWith("prop-") }
    val hitCameraOrProps = TargetEntity.any {
        val name = it.getName()
        name.startsWith("prop-") || (!studio && name == "cam-mini")
    }
    val tapTarget = TargetEntity.any {
        val name = it.getName()
        name.startsWith("prop-") || (!studio && (name == "cam-mini" || name.startsWith("shot-pin-")))
    }
    val tap = if (!canManipulate) Modifier else Modifier.pointerInput(context) {
        detectSpatialTapGesture(context = context, targetedToEntity = tapTarget) { hit ->
            val name = hit.targetEntity?.getName().orEmpty()
            when {
                name.startsWith("shot-pin-") -> {
                    val id = name.removePrefix("shot-pin-")
                    store.state.value.board.firstOrNull { it.id == id }?.let {
                        store.jumpToShotCamera(it)
                        store.setMrPipVisible(true)
                        if ((it.motion?.samples?.size ?: 0) >= 2) store.startMotionPlayback(it)
                        runCatching { haptic.feedback(HapticStep, HandController.Right) }
                    }
                }
                name == "cam-mini" -> runCatching { haptic.feedback(HapticStep, HandController.Right) }
                else -> name.removePrefix("prop-").toIntOrNull()?.let { id ->
                    store.select(id)
                    Log.i("LensStage", "${if (studio) "Studio" else "Table"} tap selected prop-$id")
                }
            }
        }
    }
    val drag = if (!canManipulate) Modifier else Modifier.pointerInput(context, density, lengths) {
        val target = PropGestureTarget()
        val motion = GestureDeltaFilter(response = TABLE_DRAG_RESPONSE)
        var anchor: FloorDragAnchor? = null
        var dragInput: StageDragInput? = null
        var start = V3()
        var lastPosition = V3()
        var cameraTarget = false
        var fine = false
        var cameraRayPoint: V3? = null
        var hitLimit = false
        var inputMode: String? = null
        var gesture: Any? = null
        fun meters(pixel: Float) = with(density) { lengths.dpToLength(pixel.toDp(), LengthUnit.Meters) }
        fun ray(value: SpatialDragValue) = when (value.interactionKind) {
            InteractionKind.Pointer, InteractionKind.RayBasedPinch -> renderer?.stageDragRay(value.inputDevicePose)
            else -> null
        }
        fun reset() {
            store.commitGestureUndo(gesture)
            gesture = null
            target.clear()
            motion.clear()
            anchor = null
            dragInput = null
            inputMode = null
            hitLimit = false
            cameraTarget = false
            cameraRayPoint = null
        }
        detectSpatialDragGesture(
            context = context, targetedToEntity = hitCameraOrProps,
            onDragStart = { _, value ->
                reset()
                val name = value.targetEntity?.getName()
                val id = name?.removePrefix("prop-")?.toIntOrNull()
                val snapshot = store.state.value
                val prop = snapshot.props.firstOrNull { it.id == id }
                fine = !studio && snapshot.fineDrag && prop != null
                if (name == "cam-mini") {
                    cameraTarget = true
                    start = mrTableCameraPosition(snapshot.camera.position)
                    anchor = ray(value)?.let { FloorDragAnchor.start(start, it) }
                    dragInput = StageDragInput(untrackedPointer = value.untrackedPointer)
                } else if (prop != null && target.lock(prop.id, snapshot.selected, store::select)) {
                    gesture = store.beginGestureUndo()
                    store.finishConstruction()
                    store.finishSceneAdjustment()
                    start = prop.position
                    lastPosition = start
                    dragInput = StageDragInput(untrackedPointer = prop.lamp == null && value.untrackedPointer)
                    if (prop.lamp == null) anchor = ray(value)?.let { FloorDragAnchor.start(start, it) }
                }
            },
            onDragEnd = {
                if (cameraTarget && inputMode != null) {
                    store.dragMrCamera(motion.drain())
                    finishGesture()
                }
                target.id?.let { id ->
                    if (inputMode != null) {
                        if (!fine && lastPosition != start) renderer?.settleActorAfterDrag(id, gesture)
                        finishGesture()
                        val snapshot = store.state.value
                        val position = snapshot.props.firstOrNull { it.id == id }?.position
                        Log.i("LensStage", "${if (studio) "Studio" else "Table"} drag ended prop-$id " +
                            "mode=$inputMode start=$start last=$lastPosition position=$position " +
                            "limited=$hitLimit selected=${snapshot.selected}")
                    }
                }
                reset()
            },
            onDragCancel = { reset() },
            onDrag = dragSample@{ value ->
                val id = target.id
                val prop = store.state.value.props.firstOrNull { it.id == id }
                if (!cameraTarget && prop == null) return@dragSample
                val scene = renderer ?: return@dragSample
                val absolute = anchor?.let { locked -> ray(value)?.let(locked::target) }
                val delta = if (inputMode == "ray" ||
                    (inputMode == null && anchor != null &&
                        (value.interactionKind == InteractionKind.RayBasedPinch || absolute != null && absolute != start))
                ) {
                    inputMode = "ray"
                    val point = absolute ?: return@dragSample
                    val offset = if (cameraTarget) {
                        (point + (cameraRayPoint ?: start) * -1f).also { cameraRayPoint = point }
                    } else point + checkNotNull(prop).position * -1f
                    if (cameraTarget) motion.push(offset)
                    else if (studio) offset else tableRayDelta(start, point, checkNotNull(prop).position, fine)
                } else {
                    val input = dragInput ?: return@dragSample
                    val wasPlanar = input.planar
                    val d = value.dragAmount
                    val pixels = input.pixels(V3(d.x, -d.y, d.z), tabletop = !studio, untrackedPointer = value.untrackedPointer)
                    if (wasPlanar && !input.planar) motion.clear()
                    if (pixels == null) return@dragSample
                    inputMode = if (input.planar) "planar" else "spatial"
                    val local = scene.stageDelta(Vector3(meters(pixels.x), meters(pixels.y), meters(pixels.z)))
                    if (studio) local else motion.push(if (fine) local * .25f else local)
                }
                if (cameraTarget) {
                    if (delta != V3()) store.dragMrCamera(delta)
                    return@dragSample
                }
                checkNotNull(prop)
                val movement = if (prop.lamp != null) delta else delta.copy(y = 0f)
                if (movement != V3()) {
                    store.dragProp(prop.id, movement, gesture)
                    lastPosition = store.state.value.props.firstOrNull { it.id == id }?.position ?: lastPosition
                    val correction = (prop.position + movement) + lastPosition * -1f
                    hitLimit = hitLimit || abs(correction.x) > .001f || abs(correction.y) > .001f || abs(correction.z) > .001f
                }
            },
        )
    }
    val scale = if (!canManipulate) Modifier else Modifier.pointerInput(context) {
        val motion = GestureDeltaFilter()
        val target = PropGestureTarget()
        var gesture: Any? = null
        detectSpatialScaleGesture(context = context, targetedToEntity = hitProps, onScaleEnd = {
            target.id?.let {
                val tail = motion.drain().x
                if (tail != 0f) store.scaleBy(it, exp(tail), gesture)
                finishGesture()
            }
            target.clear()
            store.commitGestureUndo(gesture)
            gesture = null
        }) { value ->
            val id = target.id ?: value.targetEntity?.getName()?.removePrefix("prop-")?.toIntOrNull()
            val factor = value.scaleValue
            if (id != null && factor.isFinite() && factor > 0f && factor != 1f) {
                if (target.lock(id, store.state.value.selected, store::select)) {
                    motion.clear()
                    gesture = store.beginGestureUndo()
                }
                val pass = motion.push(V3(x = ln(factor.coerceIn(.25f, 4f)))).x
                target.id?.let { store.scaleBy(it, exp(pass), gesture) }
            }
        }
    }
    val rotate = if (!canManipulate) Modifier else Modifier.pointerInput(context) {
        val motion = GestureDeltaFilter()
        val target = PropGestureTarget()
        var cameraTarget = false
        var gesture: Any? = null
        detectSpatialRotateGesture(context = context, targetedToEntity = hitCameraOrProps, onRotateEnd = {
            if (cameraTarget) {
                val tail = motion.drain().x
                if (tail != 0f) store.look(tail, 0f)
                finishGesture()
            }
            target.id?.let {
                val tail = motion.drain().x
                if (tail != 0f) store.rotateYawBy(it, tail, gesture)
                finishGesture()
            }
            cameraTarget = false
            target.clear()
            store.commitGestureUndo(gesture)
            gesture = null
        }) { value ->
            val delta = gestureYawDelta(value.rotation.degree, value.rotation.axis.y, value.rotation.axis.z)
            if (abs(delta) <= .01f) return@detectSpatialRotateGesture
            val name = value.targetEntity?.getName()
            if (target.id == null && !cameraTarget && name == "cam-mini") {
                cameraTarget = true
                motion.clear()
            }
            if (cameraTarget) {
                store.look(motion.push(V3(x = delta)).x, 0f)
                return@detectSpatialRotateGesture
            }
            val id = target.id ?: name?.removePrefix("prop-")?.toIntOrNull()
            if (id != null) {
                if (target.lock(id, store.state.value.selected, store::select)) {
                    motion.clear()
                    gesture = store.beginGestureUndo()
                }
                target.id?.let { store.rotateYawBy(it, motion.push(V3(x = delta)).x, gesture) }
            }
        }
    }
    SpatialView(modifier = Modifier.fillMaxSize().then(tap).then(drag).then(scale).then(rotate), attachments = {
        AttachmentPanel("director") {
            if (studio) StudioBar(studioReady, showReveal, latestExposure, { reviewId = it }) { review ->
                if (studioReady) {
                    returnToReview = review
                    store.finishConstruction()
                    com.lensstage.app.state.MotionRecorder.cancel()
                    StudioKeys.clear()
                    showStudioHud(false)
                    store.markStudioReady(false)
                    studioReady = false
                    returning = true
                }
            } else Row(
                Modifier.glassPanel(24.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val level = state.tableAlignment
                if (aligning && level != null && preview == null) {
                    Control("倾斜展示", tier = ControlTier.GHOST) {
                        store.alignTable(null)
                        aligning = false
                    }
                    for (cm in listOf(-5, -1, 1, 5)) {
                        val moved = level.shift(cm)
                        val direction = if (cm > 0) "升" else "降"
                        Control("$direction ${abs(cm)} cm", enabled = moved != level, minHeight = 56.dp) {
                            store.alignTable(moved)
                        }
                    }
                    Control("完成", tier = ControlTier.PRIMARY) { aligning = false }
                    return@Row
                }
                Control("造景", tier = ControlTier.GHOST) {
                    if (!navigator.restoreWindowContainer(DESK_ID, tag = "controls")) {
                        navigator.openWindowContainer(DESK_ID, tag = "controls")
                    }
                }
                if (state.board.isNotEmpty() || state.archivedShots.isNotEmpty()) {
                    val busy = batch?.active == true || videoWork.values.any { it.active } || endWork.isNotEmpty() ||
                        (state.board + state.archivedShots).any { it.source == "生成中" }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (busy) PulsingDot(GlassMint, active = true)
                        Control("审片", fontSize = 15.sp) {
                            val id = boardId(0)
                            if (!navigator.restoreWindowContainer(id, tag = "wall")) navigator.openWindowContainer(id, tag = "wall")
                        }
                    }
                }
                Control("沙盘 · ${state.tableView.label}", enabled = preview == null, fontSize = 15.sp) {
                    store.cycleTableView()
                }
                Control(if (level == null) "贴桌" else "调桌高", chosen = level != null,
                    enabled = preview == null, fontSize = 15.sp) {
                    store.alignTable(level ?: TableAlignment())
                    aligning = true
                }
                Control("归位", enabled = preview == null && handledRecenter == state.recenterSeq,
                    tier = ControlTier.GHOST, fontSize = 15.sp) {
                    store.recenterTable()
                }
                if (state.hasScene) DropIn()
            }
        }
        AttachmentPanel("osd") {
            if (studio && state.monitorVisible && state.recording) com.lensstage.app.ui.ViewfinderOsd()
        }
        if (studio) {
            AttachmentPanel("storyboard") {
                if (showReveal) latestExposure?.let { shot ->
                    StudioShotReveal(shot) { reviewId = null }
                }
            }
        }
    }, initial = { content, attachments ->
        val scene = FilmSetRenderer(studio, content)
        content.addEntity(scene.root)
        val initStart = System.nanoTime()
        scene.initialize(store.state.value)
        if (studio) {
            val monitor = Entity()
            content.addEntity(monitor)
            scene.attachMonitor(monitor)
            attachments.entity("osd")?.let { osd ->
                osd.components.get<TransformComponent>()?.setPosition(Vector3(MONITOR_OFFSET_X, 1.86f, -1.67f))
                osd.enabled = false
                content.addEntity(osd)
                osdEntity = osd
            }
            attachments.entity("storyboard")?.let { wall ->
                wall.components.get<TransformComponent>()?.setPosition(Vector3(0f, 1.63f, -1.19f))
                wall.enabled = false
                content.addEntity(wall)
                storyboardEntity = wall
            }
        }
        val bar = checkNotNull(attachments.entity("director"))
        bar.components.get<TransformComponent>()?.apply {
            setPosition(if (studio) Vector3(0f, 1.65f + STUDIO_BAR_HEIGHT, STUDIO_BAR_DEPTH) else Vector3(0f, -.408f, .55f))
        }
        if (studio) {
            bar.enabled = false
            barEntity = bar
        }
        content.addEntity(bar)
        if (studio) Log.i("LensStageTravel", "stageInitMs=${(System.nanoTime() - initStart) / 1e6f}")
        renderer = scene
    }, update = { _, _ ->
        renderer?.sync(displayed)
        renderer?.showHud(studioHud && !showReveal, displayed)
        osdEntity?.enabled = studioHud && !showReveal && state.monitorVisible && state.recording
        storyboardEntity?.enabled = showReveal
    })

}
