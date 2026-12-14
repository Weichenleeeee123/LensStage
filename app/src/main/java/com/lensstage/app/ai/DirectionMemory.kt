package com.lensstage.app.ai

import com.lensstage.app.domain.BlockingIntent
import com.lensstage.app.domain.Prop
import org.json.JSONArray
import org.json.JSONObject

private inline fun forEachResolvedRelation(
    props: List<Prop>,
    visit: (kind: String, subject: Int, target: Int, via: Int?) -> Unit,
): String {
    val tagged = props.mapNotNull { prop -> prop.direction?.takeIf { it.key.isNotBlank() }?.let { it to prop.id } }
    val ids = tagged.groupBy({ it.first.key }, { it.second })
    for ((tag, subject) in tagged) {
        if (ids[tag.key]?.singleOrNull() != subject) continue
        for (link in tag.links.distinct()) {
            if (link.kind.isBlank()) continue
            val target = ids[link.target]?.singleOrNull() ?: continue
            val via = if (link.via != null) ids[link.via]?.singleOrNull() ?: continue else null
            val camera = link.kind.startsWith("camera_")
            visit(link.kind.removePrefix("camera_"), if (camera) -1 else subject, target, via)
        }
    }
    return tagged.firstOrNull { it.first.beat.isNotBlank() }?.first?.beat.orEmpty()
}

/** Resolve against the current cast only. A missing intermediate object invalidates the whole link. */
internal fun directionContext(props: List<Prop>): JSONObject {
    val relations = JSONArray()
    val beat = forEachResolvedRelation(props) { kind, subject, target, via ->
        val relation = JSONObject().put("kind", kind).put("subject", subject).put("target", target)
        if (via != null) relation.put("via", via)
        relations.put(relation)
    }
    return JSONObject().put("beat", beat).put("relations", relations)
}

internal fun directionIntents(props: List<Prop>): List<BlockingIntent> {
    val intents = mutableListOf<BlockingIntent>()
    forEachResolvedRelation(props) { kind, subject, target, via ->
        intents += BlockingIntent(kind, subject, target, via)
    }
    return intents
}
