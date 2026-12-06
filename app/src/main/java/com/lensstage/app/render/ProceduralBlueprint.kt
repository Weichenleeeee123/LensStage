package com.lensstage.app.render

import com.lensstage.app.domain.*
import org.json.JSONArray
import org.json.JSONObject

/** Dimensions and offsets are in metres. Child transforms inherit parent scale and rotation. */
object ProceduralBlueprint {
    fun encode(model: Model.Blueprint): JSONObject {
        fun vector(value: V3) = JSONArray(listOf(value.x, value.y, value.z))
        fun node(value: Primitive): JSONObject = JSONObject()
            .put("type", value.shape.name).put("position", vector(value.position))
            .put("rotation", vector(value.rotation)).put("size", vector(value.size))
            .put("shade", value.shade).put("color", value.color?.let(::vector)).put("emissive", value.emissive)
            .put("children", JSONArray(value.children.map(::node)))
        return JSONObject().put("name", model.title).put("root", node(model.root))
    }

    fun decode(json: String): Model.Blueprint {
        val doc = JSONObject(json)
        var remaining = 256

        fun consumeNode(depth: Int) {
            require(depth <= 12 && --remaining >= 0) { "Blueprint exceeds the scene budget" }
        }

        fun vec3(obj: JSONObject, key: String, fallback: V3?): V3? {
            if (!obj.has(key)) return fallback
            val values = obj.getJSONArray(key)
            require(values.length() == 3) { "$key must have 3 elements" }
            fun axis(i: Int) = values.getDouble(i).toFloat().also { require(it.isFinite()) }
            return V3(axis(0), axis(1), axis(2))
        }

        fun optColor(obj: JSONObject, fallback: V3? = null): V3? {
            val c = vec3(obj, "color", fallback) ?: return null
            require(c.x in 0f..1f && c.y in 0f..1f && c.z in 0f..1f) { "Color channels must be in 0..1" }
            return c
        }

        fun optEmissive(obj: JSONObject, fallback: Float = 0f): Float {
            val e = obj.optDouble("emissive", fallback.toDouble()).toFloat()
            require(e.isFinite() && e in 0f..1f) { "Emissive must be in 0..1" }
            return e
        }

        fun optShade(obj: JSONObject, fallback: Float = 0.82f): Float {
            val s = obj.optDouble("shade", fallback.toDouble()).toFloat()
            require(s.isFinite() && s in 0f..1f) { "Shade must be in 0..1" }
            return s
        }

        fun checkPositiveSize(size: V3) {
            require(minOf(size.x, size.y, size.z) > 0f && maxOf(size.x, size.y, size.z) <= 24f) {
                "Invalid primitive size $size"
            }
        }

        fun boxPart(
            depth: Int,
            pos: V3,
            size: V3,
            shade: Float,
            color: V3? = null,
            emissive: Float = 0f,
            rot: V3 = V3()
        ): Primitive {
            consumeNode(depth)
            return Primitive(Solid.BOX, pos, rot, size, emptyList(), shade, color, emissive)
        }

        fun cylPart(
            depth: Int,
            pos: V3,
            size: V3,
            shade: Float,
            color: V3? = null,
            emissive: Float = 0f,
            rot: V3 = V3()
        ): Primitive {
            consumeNode(depth)
            return Primitive(Solid.CYLINDER, pos, rot, size, emptyList(), shade, color, emissive)
        }

        fun spherePart(
            depth: Int,
            pos: V3,
            size: V3,
            shade: Float,
            color: V3? = null,
            emissive: Float = 0f
        ): Primitive {
            consumeNode(depth)
            return Primitive(Solid.SPHERE, pos, V3(), size, emptyList(), shade, color, emissive)
        }

        fun conePart(
            depth: Int,
            pos: V3,
            size: V3,
            shade: Float,
            color: V3? = null,
            emissive: Float = 0f
        ): Primitive {
            consumeNode(depth)
            return Primitive(Solid.CONE, pos, V3(), size, emptyList(), shade, color, emissive)
        }

        fun expandStairs(obj: JSONObject, depth: Int, pos: V3, rot: V3): Primitive {
            val steps = obj.optInt("steps", 4)
            require(steps in 2..12) { "stairs steps must be in 2..12" }
            val size = vec3(obj, "size", V3(1.4f, 0.72f, 1.2f))!!
            checkPositiveSize(size)
            val shade = optShade(obj, 0.78f)
            val color = optColor(obj)
            val emissive = optEmissive(obj, 0f)
            val stepH = size.y / steps
            val stepD = size.z / steps
            val children = List(steps) { i ->
                val runD = size.z - i * stepD
                val centerY = i * stepH + stepH * 0.5f
                val centerZ = -0.5f * i * stepD
                boxPart(depth + 1, V3(0f, centerY, centerZ), V3(size.x, stepH, runD), shade, color, emissive)
            }
            return Primitive(Solid.GROUP, pos, rot, V3(1f, 1f, 1f), children, shade, color, emissive)
        }

        fun expandRailing(obj: JSONObject, depth: Int, pos: V3, rot: V3): Primitive {
            val posts = obj.optInt("posts", 5)
            require(posts in 2..16) { "railing posts must be in 2..16" }
            val size = vec3(obj, "size", V3(2.2f, 1.0f, 0.08f))!!
            checkPositiveSize(size)
            val shade = optShade(obj, 0.62f)
            val color = optColor(obj)
            val emissive = optEmissive(obj, 0f)
            val railH = (size.y * 0.07f).coerceIn(0.03f, 0.12f)
            val curbH = (size.y * 0.08f).coerceIn(0.03f, 0.14f)
            val postW = (size.z * 0.78f).coerceIn(0.03f, 0.14f)
            val children = buildList {
                // Top handrail & mid-rail
                add(boxPart(depth + 1, V3(0f, size.y - railH * 0.5f, 0f), V3(size.x, railH, size.z), shade, color, emissive))
                add(boxPart(depth + 1, V3(0f, size.y * 0.52f, 0f), V3(size.x, railH * 0.75f, size.z * 0.8f), shade, color, emissive))
                // Base curb
                add(boxPart(depth + 1, V3(0f, curbH * 0.5f, 0f), V3(size.x, curbH, size.z * 1.15f), shade, color, emissive))
                val span = (size.x - postW).coerceAtLeast(0.05f)
                val postH = (size.y - curbH).coerceAtLeast(0.05f)
                for (i in 0 until posts) {
                    val x = -span * 0.5f + span * i / (posts - 1).toFloat()
                    add(boxPart(depth + 1, V3(x, curbH + postH * 0.5f, 0f), V3(postW, postH, postW), shade, color, emissive))
                }
            }
            return Primitive(Solid.GROUP, pos, rot, V3(1f, 1f, 1f), children, shade, color, emissive)
        }

        fun expandNeonSign(obj: JSONObject, depth: Int, pos: V3, rot: V3): Primitive {
            val size = vec3(obj, "size", V3(0.90f, 0.52f, 0.14f))!!
            checkPositiveSize(size)
            val frameShade = optShade(obj, 0.30f)
            val neonColor = optColor(obj, V3(0.22f, 0.85f, 0.96f))!!
            val emissive = optEmissive(obj, 0.88f)
            val frameT = (minOf(size.x, size.y) * 0.10f).coerceIn(0.025f, 0.08f)
            val innerW = (size.x - frameT * 2f).coerceAtLeast(0.08f)
            val innerH = (size.y - frameT * 2f).coerceAtLeast(0.06f)
            val children = listOf(
                // Metal housing outer frame (top, bottom, left, right)
                boxPart(depth + 1, V3(0f, size.y * 0.5f - frameT * 0.5f, 0f), V3(size.x, frameT, size.z), frameShade),
                boxPart(depth + 1, V3(0f, -size.y * 0.5f + frameT * 0.5f, 0f), V3(size.x, frameT, size.z), frameShade),
                boxPart(depth + 1, V3(-size.x * 0.5f + frameT * 0.5f, 0f, 0f), V3(frameT, innerH, size.z), frameShade),
                boxPart(depth + 1, V3(size.x * 0.5f - frameT * 0.5f, 0f, 0f), V3(frameT, innerH, size.z), frameShade),
                // Double-sided self-luminous lightbox faces
                boxPart(depth + 1, V3(0f, 0f, size.z * 0.30f), V3(innerW, innerH, size.z * 0.16f), 0.92f, neonColor, emissive),
                boxPart(depth + 1, V3(0f, 0f, -size.z * 0.30f), V3(innerW, innerH, size.z * 0.16f), 0.92f, neonColor, emissive),
                // Dual glowing horizontal accent tubes
                boxPart(depth + 1, V3(0f, innerH * 0.18f, size.z * 0.46f), V3(innerW * 0.84f, frameT * 0.45f, size.z * 0.10f), 0.98f, neonColor, (emissive * 1.05f).coerceAtMost(1f)),
                boxPart(depth + 1, V3(0f, -innerH * 0.18f, size.z * 0.46f), V3(innerW * 0.68f, frameT * 0.45f, size.z * 0.10f), 0.98f, neonColor, (emissive * 1.05f).coerceAtMost(1f))
            )
            return Primitive(Solid.GROUP, pos, rot, V3(1f, 1f, 1f), children, frameShade, neonColor, emissive)
        }

        fun expandArchway(obj: JSONObject, depth: Int, pos: V3, rot: V3): Primitive {
            val size = vec3(obj, "size", V3(1.8f, 2.3f, 0.32f))!!
            checkPositiveSize(size)
            val thickness = obj.optDouble("thickness", 0.24).toFloat()
            require(thickness.isFinite() && thickness in 0.06f..(minOf(size.x, size.y) * 0.45f)) {
                "archway thickness $thickness out of valid range"
            }
            val shade = optShade(obj, 0.80f)
            val color = optColor(obj)
            val emissive = optEmissive(obj, 0f)
            val plinthH = (thickness * 0.48f).coerceAtLeast(0.06f)
            val lintelH = thickness * 1.1f
            val pierH = (size.y - plinthH - lintelH).coerceAtLeast(0.2f)
            val pierX = size.x * 0.5f - thickness * 0.5f
            val haunchOffset = thickness * 0.82f
            val children = listOf(
                // Twin stone plinths
                boxPart(depth + 1, V3(-pierX, plinthH * 0.5f, 0f), V3(thickness * 1.25f, plinthH, size.z * 1.15f), shade * 0.86f, color, emissive),
                boxPart(depth + 1, V3(pierX, plinthH * 0.5f, 0f), V3(thickness * 1.25f, plinthH, size.z * 1.15f), shade * 0.86f, color, emissive),
                // Twin upright piers
                boxPart(depth + 1, V3(-pierX, plinthH + pierH * 0.5f, 0f), V3(thickness, pierH, size.z), shade, color, emissive),
                boxPart(depth + 1, V3(pierX, plinthH + pierH * 0.5f, 0f), V3(thickness, pierH, size.z), shade, color, emissive),
                // Top lintel & cornice cap
                boxPart(depth + 1, V3(0f, size.y - lintelH * 0.55f, 0f), V3(size.x + thickness * 0.25f, lintelH * 0.82f, size.z * 1.12f), shade, color, emissive),
                boxPart(depth + 1, V3(0f, size.y - lintelH * 0.12f, 0f), V3(size.x + thickness * 0.45f, lintelH * 0.28f, size.z * 1.24f), shade * 0.90f, color, emissive),
                // Inner bevelled haunch blocks
                boxPart(depth + 1, V3(-pierX + haunchOffset * 0.45f, size.y - lintelH - haunchOffset * 0.35f, 0f), V3(thickness * 0.65f, thickness * 0.65f, size.z * 0.94f), shade * 0.92f, color, emissive, rot = V3(0f, 0f, 45f)),
                boxPart(depth + 1, V3(pierX - haunchOffset * 0.45f, size.y - lintelH - haunchOffset * 0.35f, 0f), V3(thickness * 0.65f, thickness * 0.65f, size.z * 0.94f), shade * 0.92f, color, emissive, rot = V3(0f, 0f, -45f))
            )
            return Primitive(Solid.GROUP, pos, rot, V3(1f, 1f, 1f), children, shade, color, emissive)
        }

        fun expandBooth(obj: JSONObject, depth: Int, pos: V3, rot: V3): Primitive {
            val size = vec3(obj, "size", V3(1.65f, 1.05f, 1.55f))!!
            checkPositiveSize(size)
            val shade = optShade(obj, 0.78f)
            val leather = optColor(obj, V3(0.58f, 0.24f, 0.22f))!!
            val woodColor = V3(0.24f, 0.20f, 0.18f)
            val topColor = V3(0.84f, 0.80f, 0.72f)
            val benchD = size.z * 0.28f
            val benchZ = size.z * 0.5f - benchD * 0.5f
            val seatH = size.y * 0.42f
            val tableH = size.y * 0.72f
            val children = buildList {
                for (sign in listOf(-1f, 1f)) {
                    val zBench = sign * benchZ
                    val zBack = sign * (size.z * 0.5f - benchD * 0.16f)
                    // Plinth, leather cushion seat, stitched tall backrest
                    add(boxPart(depth + 1, V3(0f, seatH * 0.34f, zBench), V3(size.x * 0.96f, seatH * 0.68f, benchD * 0.88f), 0.32f, woodColor))
                    add(boxPart(depth + 1, V3(0f, seatH * 0.84f, zBench), V3(size.x, seatH * 0.32f, benchD), shade, leather))
                    add(boxPart(depth + 1, V3(0f, (seatH + size.y) * 0.5f, zBack), V3(size.x, size.y - seatH, benchD * 0.32f), shade, leather))
                }
                // Diner center table
                add(boxPart(depth + 1, V3(0f, tableH, 0f), V3(size.x * 0.94f, 0.055f, size.z * 0.40f), 0.86f, topColor))
                add(cylPart(depth + 1, V3(0f, tableH * 0.5f, 0f), V3(0.08f, tableH, 0.08f), 0.35f, woodColor))
                add(boxPart(depth + 1, V3(0f, 0.025f, 0f), V3(size.x * 0.42f, 0.05f, size.z * 0.26f), 0.30f, woodColor))
            }
            return Primitive(Solid.GROUP, pos, rot, V3(1f, 1f, 1f), children, shade, leather, 0f)
        }

        fun expandLanternPost(obj: JSONObject, depth: Int, pos: V3, rot: V3): Primitive {
            val size = vec3(obj, "size", V3(0.48f, 2.35f, 0.48f))!!
            checkPositiveSize(size)
            val shade = optShade(obj, 0.34f)
            val glowColor = optColor(obj, V3(1.0f, 0.76f, 0.38f))!!
            val emissive = optEmissive(obj, 0.90f)
            val ironColor = V3(0.24f, 0.26f, 0.29f)
            val baseR = minOf(size.x, size.z) * 0.55f
            val lanternR = (minOf(size.x, size.z) * 0.42f).coerceIn(0.08f, 0.38f)
            val armSpan = (size.x * 0.42f).coerceAtLeast(0.16f)
            val poleTopY = size.y
            val lanternY = size.y - lanternR * 1.35f
            val children = listOf(
                // Cast-iron stepped pedestal + tall pole
                cylPart(depth + 1, V3(0f, 0.06f, 0f), V3(baseR, 0.12f, baseR), shade, ironColor),
                cylPart(depth + 1, V3(0f, 0.20f, 0f), V3(baseR * 0.65f, 0.16f, baseR * 0.65f), shade, ironColor),
                cylPart(depth + 1, V3(0f, poleTopY * 0.5f, 0f), V3(0.075f, poleTopY, 0.075f), shade, ironColor),
                // Cantilever arm & lantern cap
                boxPart(depth + 1, V3(armSpan * 0.5f, poleTopY - 0.04f, 0f), V3(armSpan, 0.06f, 0.06f), shade, ironColor),
                conePart(depth + 1, V3(armSpan, lanternY + lanternR * 0.85f, 0f), V3(lanternR * 1.45f, lanternR * 0.85f, lanternR * 1.45f), shade, ironColor),
                // Self-luminous warm vintage bulb/lantern globe + finial
                spherePart(depth + 1, V3(armSpan, lanternY, 0f), V3(lanternR, lanternR * 1.15f, lanternR), 0.96f, glowColor, emissive),
                boxPart(depth + 1, V3(armSpan, lanternY - lanternR * 0.72f, 0f), V3(0.045f, 0.07f, 0.045f), shade, ironColor)
            )
            return Primitive(Solid.GROUP, pos, rot, V3(1f, 1f, 1f), children, shade, glowColor, emissive)
        }

        fun node(obj: JSONObject, depth: Int): Primitive {
            consumeNode(depth)
            val typeStr = obj.getString("type").trim().uppercase()
            val pos = vec3(obj, "position", V3())!!
            val rot = vec3(obj, "rotation", V3())!!
            return when (typeStr) {
                "STAIRS" -> expandStairs(obj, depth, pos, rot)
                "RAILING" -> expandRailing(obj, depth, pos, rot)
                "NEON_SIGN" -> expandNeonSign(obj, depth, pos, rot)
                "ARCHWAY" -> expandArchway(obj, depth, pos, rot)
                "BOOTH" -> expandBooth(obj, depth, pos, rot)
                "LANTERN_POST" -> expandLanternPost(obj, depth, pos, rot)
                else -> {
                    val shape = Solid.valueOf(typeStr)
                    val size = vec3(obj, "size", V3(1f, 1f, 1f))!!
                    checkPositiveSize(size)
                    val children = obj.optJSONArray("children")
                    val shade = optShade(obj, 0.82f)
                    val color = optColor(obj)
                    val emissive = optEmissive(obj, 0f)
                    Primitive(
                        shape = shape,
                        position = pos,
                        rotation = rot,
                        size = size,
                        children = List(children?.length() ?: 0) { node(children!!.getJSONObject(it), depth + 1) },
                        shade = shade,
                        color = color,
                        emissive = emissive
                    )
                }
            }
        }

        return Model.Blueprint(doc.getString("name"), node(doc.getJSONObject("root"), 0))
    }
}
