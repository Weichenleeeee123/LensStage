package com.lensstage.app.content

import androidx.compose.runtime.*
import com.lensstage.app.render.FilmSetRenderer
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.foundation.content.SpatialView

@Composable
fun HomeStage() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    var renderer by remember { mutableStateOf<FilmSetRenderer?>(null) }
    DisposableEffect(Unit) { onDispose { renderer?.close() } }
    SpatialView(initial = { content, _ ->
        val scene = FilmSetRenderer(true)
        renderer = scene
        content.addEntity(scene.root)
        store.stage(true)
        store.transition(1f)
        scene.initialize(store.state.value)
    }, update = { _, _ -> renderer?.sync(state) })
}
