package com.lensstage.app.content

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.lensstage.app.DESK_ID
import com.lensstage.app.TABLE_ID
import com.lensstage.app.audio.SoundCue
import com.lensstage.app.audio.StudioAudio
import com.lensstage.app.render.FilmSetRenderer
import com.lensstage.app.platform.StudioKeys
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.Space
import com.lensstage.app.ui.Control
import com.lensstage.app.ui.DropIn
import com.lensstage.app.ui.StudioBar
import com.lensstage.app.ui.glassPanel
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialRotateGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialScaleGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun HomeStage(studio: Boolean) {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val navigator = LocalSpatialNavigator.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val lengths = LocalPhysicalLengthConverter.current
    var renderer by remember { mutableStateOf<FilmSetRenderer?>(null) }
    var osdEntity by remember { mutableStateOf<com.pico.spatial.core.ecs.Entity?>(null) }
    var returning by remember { mutableStateOf(false) }
    var studioReady by remember { mutableStateOf(false) }
    var cueGeneration by remember { mutableStateOf<Int?>(null) }
    val ownsBuild = (state.space == Space.STUDIO) == studio
    LaunchedEffect(renderer, state.construction?.generation, ownsBuild) {
        val scene = renderer ?: return@LaunchedEffect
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
    LaunchedEffect(studio) {
        if (!studio) return@LaunchedEffect
        val displayed=store.state.value.board.filter { it.image!=null }.mapTo(mutableSetOf()) { it.id }
        store.state.map { it.board }.distinctUntilChanged().collect { frames ->
            for (frame in frames) if (frame.image!=null && displayed.add(frame.id)) {
                val slot=(frame.number-1)%3
                val id=com.lensstage.app.boardId(slot)
                if (!navigator.restoreWindowContainer(id,tag="wall"))
                    navigator.openWindowContainer(id,tag="wall")
            }
        }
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
    LaunchedEffect(studio, state.flashSeq) {
        if (!studio || state.flashSeq == 0L) return@LaunchedEffect
        val steps = 7
        for (i in 0..steps) {
            val alpha = 0.85f * (1f - i.toFloat() / steps)
            renderer?.setFlash(alpha)
            kotlinx.coroutines.delay(20)
        }
        renderer?.setFlash(0f)
    }
    LaunchedEffect(renderer, returning) {
        if (renderer == null) return@LaunchedEffect
        if (!studio) {
            navigator.openWindowContainer(com.lensstage.app.boardId(0),tag="wall")
            navigator.openWindowContainer(DESK_ID, tag = "controls")
            return@LaunchedEffect
        }
        if (!returning) {
            StudioAudio.warmup(context)
            store.stage(true)
            navigator.minimizeWindowContainer(TABLE_ID)
            navigator.minimizeWindowContainer(DESK_ID)
            // Keep the first wall panel anchored beside the table while moving into Full Space.
        }
        StudioAudio.play(context, SoundCue.DROP_IN, renderer?.root)
        renderer?.transition(returning)
        if (returning) {
            navigator.restoreWindowContainer(TABLE_ID)
            navigator.restoreWindowContainer(DESK_ID)
            navigator.closeStage()
        } else {
            studioReady = true
            var frame = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                val dt = (now-frame)*1e-9f
                StudioKeys.advance(dt)
                val shot = store.state.value.shot
                store.advanceShot(dt)
                if (shot != null && store.state.value.shot == null)
                    Log.i("LensStage", "Completed $shot camera=${store.state.value.camera}")
                frame = now
            }
        }
    }
    val tap = if (studio) Modifier else Modifier.pointerInput(context) {
        detectSpatialTapGesture(
            context = context,
            targetedToEntity = TargetEntity.any { it.getName().startsWith("prop-") }
        ) { hit ->
            val id = hit.targetEntity?.getName()?.removePrefix("prop-")?.toIntOrNull()
            if (id != null) {
                store.select(id)
                Log.i("LensStage", "Table tap selected prop-$id")
            }
        }
    }
    val drag = if (studio) Modifier else Modifier.pointerInput(context) {
        fun meters(pixel: Float) = with(density) { lengths.dpToLength(pixel.toDp(), LengthUnit.Meters) }
        detectSpatialDragGesture(context = context, targetedToEntity = TargetEntity.any {
            it.getName().startsWith("prop-")
        }, onDragEnd = {
            Log.i("LensStage", "Table drag ended at ${store.state.value.subject.position}")
        }, onDrag = { drag ->
            val id = drag.targetEntity?.getName()?.removePrefix("prop-")?.toIntOrNull()
            if (id != null) {
                store.finishConstruction()
                val d = drag.dragAmount
                renderer?.tableDelta(Vector3(meters(d.x),meters(-d.y),meters(d.z)))?.let { store.offset(id,it) }
            }
        })
    }
    val scale = if (studio) Modifier else Modifier.pointerInput(context) {
        detectSpatialScaleGesture(
            context = context,
            targetedToEntity = TargetEntity.any { it.getName().startsWith("prop-") },
            onScaleEnd = {
                Log.i("LensStage", "Table scale ended at ${store.state.value.subject.scale}")
            }
        ) { value ->
            val id = value.targetEntity?.getName()?.removePrefix("prop-")?.toIntOrNull()
            if (id != null && value.scaleValue != 1f) {
                store.scaleBy(id, value.scaleValue)
            }
        }
    }
    val rotate = if (studio) Modifier else Modifier.pointerInput(context) {
        detectSpatialRotateGesture(
            context = context,
            targetedToEntity = TargetEntity.any { it.getName().startsWith("prop-") },
            onRotateEnd = {
                Log.i("LensStage", "Table rotate ended at yaw=${store.state.value.subject.rotation.y}")
            }
        ) { value ->
            val id = value.targetEntity?.getName()?.removePrefix("prop-")?.toIntOrNull()
            if (id != null) {
                val delta = com.lensstage.app.domain.gestureYawDelta(
                    value.rotation.degree,
                    value.rotation.axis.y,
                    value.rotation.axis.z
                )
                if (kotlin.math.abs(delta) > 0.01f) {
                    store.rotateYawBy(id, delta)
                }
            }
        }
    }
    SpatialView(modifier = Modifier.fillMaxSize().then(tap).then(drag).then(scale).then(rotate), attachments = {
        AttachmentPanel("director") {
            if (studio) StudioBar {
                if (studioReady) {
                    store.finishConstruction()
                    com.lensstage.app.state.MotionRecorder.cancel()
                    studioReady = false
                    returning = true
                }
            } else Row(
                Modifier.glassPanel(18.dp).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Control("布景控制") { navigator.openWindowContainer(DESK_ID, tag = "controls") }
                DropIn()
            }
        }
        AttachmentPanel("osd") {
            if (studio && state.viewfinderVisible) com.lensstage.app.ui.ViewfinderOsd()
        }
    }, initial = { content, attachments ->
        val scene = FilmSetRenderer(studio, context.assets)
        content.addEntity(scene.root)
        scene.initialize(store.state.value)
        if (studio) {
            val monitor = com.pico.spatial.core.ecs.Entity()
            content.addEntity(monitor)
            scene.attachMonitor(monitor)
            attachments.entity("osd")?.let { osd ->
                osd.components.get<TransformComponent>()?.setPosition(Vector3(0f, 1.965f, -1.545f))
                osd.enabled = store.state.value.viewfinderVisible
                content.addEntity(osd)
                osdEntity = osd
            }
        }
        val bar = checkNotNull(attachments.entity("director"))
        bar.components.get<TransformComponent>()?.apply {
            setPosition(if (studio) Vector3(0f,1.12f,-1.48f) else Vector3(0f,-.257f,.268f))
        }
        content.addEntity(bar)
        renderer = scene
    }, update = { _, _ ->
        renderer?.sync(state)
        osdEntity?.enabled = state.viewfinderVisible
    })
}
