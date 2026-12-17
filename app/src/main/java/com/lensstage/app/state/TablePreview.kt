package com.lensstage.app.state

import com.lensstage.app.ai.DirectorPreview
import com.lensstage.app.domain.BuildPlayback
import com.lensstage.app.domain.Prop
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

internal fun SetState.canReplace(expected: SetState): Boolean =
    sceneRevision == expected.sceneRevision && props === expected.props && style == expected.style &&
        script == expected.script && castImagePath == expected.castImagePath &&
        customStylePrompt == expected.customStylePrompt && builtInCastStyle == expected.builtInCastStyle &&
        camera == expected.camera && focal == expected.focal && space == expected.space && !recording

internal fun SetState.numberBlueprint(items: List<Prop>): List<Prop> {
    val start = (props.maxOfOrNull { it.id } ?: 0) + 1
    return items.mapIndexed { i, prop -> prop.copy(id = start + i) }
}

/** One complete, read-only replacement for the tabletop renderer. Never installed in the draft. */
internal class TablePreview(val baseline: SetState, val plan: DirectorPreview) {
    private val items = baseline.numberBlueprint(plan.props)
    private val growingOrder = items.indices
        .filter { plan.props[it].id in plan.growingIds }
        .map { items[it].id }
    private val growing = growingOrder.toSet()
    private val settled = CompletableDeferred<Unit>()
    val scene = baseline.copy(
        props = items, style = plan.style, camera = plan.camera.camera, focal = plan.camera.focal,
        fullSet = true, selected = -1, board = emptyList(), adjustment = null,
        anchorShotId = null, recalledShotId = null, activeMotionPlayback = null,
        axisGuideVisible = false, mrPipVisible = false,
        construction = growing.takeIf { it.isNotEmpty() }?.let {
            BuildPlayback(sequence.decrementAndGet(), it, fullSet = false, staggerOrder = growingOrder)
        }
    )

    fun appliesTo(current: SetState) = current.space == Space.TABLE && current.canReplace(baseline)
    fun finishGrowth() { settled.complete(Unit) }
    val finished get() = settled.isCompleted

    // The desk and the table live in separate windows. Never block a build on a hidden table.
    suspend fun awaitGrowth() {
        val duration = scene.construction?.duration ?: 0f
        withTimeoutOrNull((duration * 1000).toLong() + 350L) { settled.await() }
    }

    private companion object {
        // Keep temporary playback generations distinct from persisted editing history.
        val sequence = AtomicInteger()
    }
}
