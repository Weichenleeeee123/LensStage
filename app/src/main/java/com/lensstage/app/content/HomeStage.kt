package com.lensstage.app.content

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lensstage.app.render.CaptureProbe
import com.pico.spatial.ui.foundation.content.SpatialView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun HomeStage() {
    var probe by remember { mutableStateOf<CaptureProbe?>(null) }
    DisposableEffect(Unit) { onDispose { probe?.close() } }
    LaunchedEffect(probe) {
        val scene = probe ?: return@LaunchedEffect
        var right = false
        while (isActive) {
            scene.positionMarker(right)
            delay(2000)
            right = !right
        }
    }
    SpatialView { content, _ ->
        val scene = CaptureProbe()
        try {
            content.addEntity(scene.root)
            scene.initialize()
            probe = scene
        } catch (error: Exception) {
            scene.close()
            throw error
        }
    }
}
