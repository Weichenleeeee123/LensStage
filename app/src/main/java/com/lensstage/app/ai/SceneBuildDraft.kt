package com.lensstage.app.ai

import com.lensstage.app.domain.*

/** In-memory only. No credentials, transport or reference image is retained. */
class SceneBuildDraft internal constructor(
    internal val graph: DirectorGraph,
    internal val script: String,
    internal val completed: Map<String, Model.CodeMesh>,
    internal val failures: Map<String, String>
)

/** Exclude failed sources, their copies and unsupported children. Remap links by identity. */
internal fun DirectorGraph.availableSubset(failed: Set<String>): DirectorGraph {
    val missing = failed.toMutableSet()
    do {
        val before = missing.size
        for (node in nodes) {
            if (node.copyOf in missing || node.on in missing || node.under in missing) missing += node.key
        }
    } while (missing.size != before)
    val kept = nodes.indices.filter { nodes[it].key !in missing }
    if (kept.isEmpty()) throw CustomMeshUnavailable("尚无可独立放置的物件")
    val indices = kept.withIndex().associate { it.value to it.index }
    val nextFocus = indices[focus] ?: kept.indexOfFirst { nodes[it].kind == "mesh" }.coerceAtLeast(0)
    val hero = kept.indexOfFirst { nodes[it].role == BuildRole.HERO }
        .takeIf { it >= 0 } ?: kept.indexOfFirst { nodes[it].kind == "mesh" }
    val active = kept.mapIndexed { index, old ->
        val n = nodes[old]
        n.copy(near = n.near?.takeUnless { it in missing },
            role = if (index == hero) BuildRole.HERO else n.role)
    }
    val links = relations.mapNotNull { link ->
        val from = if (link.subject == -1) -1 else indices[link.subject] ?: return@mapNotNull null
        val to = indices[link.target] ?: return@mapNotNull null
        val via = link.via?.let { indices[it] ?: return@mapNotNull null }
        BlockingIntent(link.kind, from, to, via)
    }
    return copy(nodes = active, focus = nextFocus, relations = links)
}
