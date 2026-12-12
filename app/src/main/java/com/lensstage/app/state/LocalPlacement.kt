package com.lensstage.app.state

import com.lensstage.app.domain.*

/** Validate only newly changed geometry. Existing contacts in authored sets must not block an unrelated edit. */
internal fun checkLocalPlacement(before: List<Prop>, after: List<Prop>) {
    val original = before.associateBy(Prop::id)
    val changed = after.filter { prop ->
        val prior = original[prop.id]
        prior == null || prior.model != prop.model || prior.position != prop.position ||
            prior.rotation != prop.rotation || prior.scale != prop.scale
    }
    val bounds = mutableMapOf<Prop, List<Bounds3>>()
    fun parts(prop: Prop) = bounds.getOrPut(prop) { propCollisionBounds(prop) }
    fun intersects(a: Prop, b: Prop): Boolean {
        // Ignore small join tolerances and contact with a supporting surface.
        val tolerance = .025f
        return parts(a).any { x -> parts(b).any { y ->
            minOf(x.max.x, y.max.x) - maxOf(x.min.x, y.min.x) > tolerance &&
                minOf(x.max.y, y.max.y) - maxOf(x.min.y, y.min.y) > tolerance &&
                minOf(x.max.z, y.max.z) - maxOf(x.min.z, y.min.z) > tolerance
        } }
    }
    for (item in changed) {
        check(insideStageDeck(item)) { "「${item.label}」超出片场，请缩小或调整位置" }
        if (item.lamp != null) continue
        for (other in after) {
            if (other.id == item.id || other.lamp != null || !intersects(item, other)) continue
            val prior = original[item.id]
            val neighbor = original[other.id]
            check(prior != null && neighbor != null && intersects(prior, neighbor)) {
                "「${item.label}」与「${other.label}」重叠，请调整尺寸或位置"
            }
        }
    }
}
