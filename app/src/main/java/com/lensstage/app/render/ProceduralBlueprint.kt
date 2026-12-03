package com.lensstage.app.render

import com.lensstage.app.domain.*
import org.json.JSONObject

/** Dimensions and offsets are in metres. Child transforms inherit parent scale and rotation. */
object ProceduralBlueprint {
    fun decode(json: String): Model.Blueprint {
        val doc = JSONObject(json)
        var remaining = 256
        fun node(obj: JSONObject, depth: Int): Primitive {
            require(depth <= 12 && --remaining >= 0) { "Blueprint exceeds the scene budget" }
            val shape = Solid.valueOf(obj.getString("type").uppercase())
            fun vector(key: String, fallback: V3): V3 {
                if (!obj.has(key)) return fallback
                val values = obj.getJSONArray(key)
                require(values.length() == 3)
                fun axis(i: Int) = values.getDouble(i).toFloat().also { require(it.isFinite()) }
                return V3(axis(0), axis(1), axis(2))
            }
            val size = vector("size", V3(1f,1f,1f))
            require(minOf(size.x,size.y,size.z) > 0)
            val children = obj.optJSONArray("children")
            val shade = obj.optDouble("shade", .82).toFloat()
            require(shade in 0f..1f)
            return Primitive(shape, vector("position", V3()), vector("rotation", V3()), size,
                List(children?.length() ?: 0) { node(children!!.getJSONObject(it), depth+1) }, shade)
        }
        return Model.Blueprint(doc.getString("name"), node(doc.getJSONObject("root"), 0))
    }
}
