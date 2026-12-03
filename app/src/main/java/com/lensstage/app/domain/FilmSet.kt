package com.lensstage.app.domain

import kotlin.math.cos
import kotlin.math.sin

data class V3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    operator fun plus(v: V3) = V3(x + v.x, y + v.y, z + v.z)
    operator fun times(scale: Float) = V3(x * scale, y * scale, z * scale)
}

enum class Family(val label: String) { ACTOR("人偶"), SET("建筑"), LIGHT("灯光") }

enum class Asset(val label: String, val family: Family) {
    STANDOFF("对峙", Family.ACTOR), GLANCE("回眸", Family.ACTOR), REACH("伸探", Family.ACTOR),
    SPRINT("奔跑", Family.ACTOR), STOOP("俯拾", Family.ACTOR), BACK_TO_BACK("背对", Family.ACTOR),
    SEATED("静坐", Family.ACTOR), KNEEL("跪望", Family.ACTOR), ARCH("石拱门", Family.SET),
    BLINDS("百叶墙", Family.SET), STREETLAMP("街灯柱", Family.SET), TABLE("长桌", Family.SET),
    AMBER("琥珀灯", Family.LIGHT), CYAN("青蓝灯", Family.LIGHT), SOFT("柔白灯", Family.LIGHT)
}

enum class Gel(val rgb: V3, val label: String) {
    WARM(V3(1f,.70f,.42f), "暖琥珀"), COOL(V3(.45f,.72f,1f), "冷青蓝"),
    WHITE(V3(1f,.96f,.88f), "柔白")
}

data class Lamp(val gel: Gel, val intensity: Float = 8500f)
enum class Solid { GROUP, BOX, CYLINDER, SPHERE, CONE }
data class Primitive(
    val shape: Solid,
    val position: V3 = V3(),
    val rotation: V3 = V3(),
    val size: V3 = V3(1f, 1f, 1f),
    val children: List<Primitive> = emptyList(),
    val shade: Float = .82f,
    val color: V3? = null,
    val emissive: Float = 0f
)

class MeshPart(
    val positions: FloatArray,
    val normals: FloatArray,
    val indices: IntArray,
    val shade: Float = .82f,
    val color: V3? = null,
    val emissive: Float = 0f
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MeshPart) return false
        return shade == other.shade &&
            color == other.color &&
            emissive == other.emissive &&
            positions.contentEquals(other.positions) &&
            normals.contentEquals(other.normals) &&
            indices.contentEquals(other.indices)
    }

    override fun hashCode(): Int {
        var result = positions.contentHashCode()
        result = 31 * result + normals.contentHashCode()
        result = 31 * result + indices.contentHashCode()
        result = 31 * result + shade.hashCode()
        result = 31 * result + (color?.hashCode() ?: 0)
        result = 31 * result + emissive.hashCode()
        return result
    }
}

sealed interface Model {
    data class Stock(val asset: Asset) : Model
    data class Blueprint(val title: String, val root: Primitive) : Model
    class CodeMesh(val title: String, val code: String, val parts: List<MeshPart>) : Model {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is CodeMesh) return false
            return title == other.title && code == other.code
        }

        override fun hashCode(): Int = 31 * title.hashCode() + code.hashCode()
    }
}

data class Prop(val id: Int, val model: Model, val position: V3, val rotation: V3 = V3(),
                val scale: Float = 1f, val lamp: Lamp? = null) {
    val label get() = when (model) {
        is Model.Stock -> model.asset.label
        is Model.Blueprint -> model.title
        is Model.CodeMesh -> model.title
    }
}

fun stock(id: Int, asset: Asset, position: V3, yaw: Float = 0f): Prop {
    val lamp = when (asset) {
        Asset.AMBER -> Lamp(Gel.WARM)
        Asset.CYAN -> Lamp(Gel.COOL, 6200f)
        Asset.SOFT -> Lamp(Gel.WHITE, 4800f)
        else -> null
    }
    return Prop(id, Model.Stock(asset), position, V3(if (lamp != null) -38f else 0f, yaw, 0f), lamp = lamp)
}

val openingSet = listOf(
    stock(1, Asset.ARCH, V3(-.38f,0f,-.97f), -8f),
    stock(2, Asset.REACH, V3(-.60f,0f,.02f), 34f),
    stock(3, Asset.KNEEL, V3(.66f,0f,.38f), -44f),
    stock(4, Asset.BLINDS, V3(1.67f,0f,-.91f), -36f),
    stock(5, Asset.AMBER, V3(-2.0f,2.35f,1.48f), -50f),
    stock(6, Asset.CYAN, V3(2.04f,2.18f,.65f), 57f),
    stock(7, Asset.SOFT, V3(.32f,2.55f,-1.78f), 173f)
)

fun radians(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()

data class Camera(val position: V3 = V3(0f,1.43f,4.2f), val yaw: Float = 0f, val pitch: Float = 0f) {
    fun translate(right: Float, up: Float, forward: Float): Camera {
        val angle = radians(yaw)
        return copy(position = position + V3(right*cos(angle)-forward*sin(angle), up,
            -right*sin(angle)-forward*cos(angle)))
    }
}

enum class Shot(val label: String) { DOLLY("推近"), TRUCK("横移"), CRANE("升摇"), ORBIT("环绕") }

fun shotPose(shot: Shot, start: Camera, t: Float): Camera {
    val u = t.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    return when (shot) {
        Shot.DOLLY -> start.translate(0f,0f,1.15f*u)
        Shot.TRUCK -> start.translate(1.45f*u,0f,0f)
        Shot.CRANE -> start.translate(0f,.82f*u,.28f*u).copy(pitch = start.pitch - 10f*u)
        Shot.ORBIT -> {
            val angle = radians(32f*u)
            val p = start.position
            start.copy(position = V3(p.x*cos(angle)+p.z*sin(angle), p.y, p.z*cos(angle)-p.x*sin(angle)),
                yaw = start.yaw + 32f*u)
        }
    }
}
