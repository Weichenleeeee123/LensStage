package com.lensstage.app.ai

import com.lensstage.app.domain.Prop
import org.json.JSONArray
import org.json.JSONObject

/** Resolve against the current cast only. A missing intermediate object invalidates the whole link. */
internal fun directionContext(props: List<Prop>): JSONObject {
    val tagged = props.mapNotNull { prop -> prop.direction?.takeIf { it.key.isNotBlank() }?.let { it to prop.id } }
    val ids = tagged.groupBy({ it.first.key }, { it.second })
    val relations = JSONArray()
    for ((tag, subject) in tagged) {
        if (ids[tag.key]?.singleOrNull() != subject) continue
        for (link in tag.links.distinct()) {
            if (link.kind.isBlank()) continue
            val target = ids[link.target]?.singleOrNull() ?: continue
            val camera = link.kind.startsWith("camera_")
            val relation = JSONObject().put("kind", link.kind.removePrefix("camera_"))
                .put("subject", if (camera) -1 else subject).put("target", target)
            if (link.via != null) relation.put("via", ids[link.via]?.singleOrNull() ?: continue)
            relations.put(relation)
        }
    }
    val beat = tagged.firstOrNull { it.first.beat.isNotBlank() }?.first?.beat.orEmpty()
    return JSONObject().put("beat", beat).put("relations", relations)
}
