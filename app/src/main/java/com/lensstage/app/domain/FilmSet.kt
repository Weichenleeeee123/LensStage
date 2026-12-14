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

enum class Gel(val rgb: V3, val label: String, val kelvin: Int) {
    WARM(V3(1f,.70f,.42f), "暖琥珀", 2900), COOL(V3(.45f,.72f,1f), "冷青蓝", 8000),
    WHITE(V3(1f,.96f,.88f), "柔白", 5000)
}

enum class LampBeam(val innerAngle: Float, val outerAngle: Float) {
    STANDARD(SPOT_INNER, SPOT_OUTER), HARD(29f, 33f), SOFT(14f, 58f)
}

data class Lamp(
    val gel: Gel, val intensity: Float = 8500f, val temperature: Int? = null,
    val beam: LampBeam = LampBeam.STANDARD
) {
    val kelvin: Int get() = temperature ?: gel.kelvin
    val rgb: V3 get() {
        if (temperature == null) return gel.rgb
        val (lower, upper) = if (kelvin <= Gel.WHITE.kelvin) Gel.WARM to Gel.WHITE else Gel.WHITE to Gel.COOL
        val mix = ((kelvin - lower.kelvin).toFloat() / (upper.kelvin - lower.kelvin)).coerceIn(0f, 1f)
        return lower.rgb * (1f - mix) + upper.rgb * mix
    }
}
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
    val emissive: Float = 0f,
    val buildTier: Int = if (emissive > .5f) BUILD_LAST_TIER else 0,
    val pivotY: Float = (1 until positions.size step 3).minOfOrNull { positions[it] } ?: 0f
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MeshPart) return false
        return shade == other.shade &&
            color == other.color &&
            emissive == other.emissive &&
            buildTier == other.buildTier && pivotY == other.pivotY &&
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
        result = 31 * result + buildTier
        result = 31 * result + pivotY.hashCode()
        return result
    }
}

sealed interface Model {
    data class Stock(val asset: Asset) : Model
    data class Blueprint(val title: String, val root: Primitive) : Model
    class CodeMesh(
        val title: String, val code: String, val parts: List<MeshPart>,
        internal val emissionBounds: List<Bounds3> = emptyList()
    ) : Model {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is CodeMesh) return false
            return title == other.title && code == other.code
        }

        override fun hashCode(): Int = 31 * title.hashCode() + code.hashCode()
    }
}

enum class BuildRole { SHELL, HERO, DRESSING }

/** Stable director keys survive numeric prop ID reassignment when a scene is installed. */
data class DirectionLink(val kind: String, val target: String, val via: String? = null)
data class DirectionTag(val key: String, val beat: String, val links: List<DirectionLink>)

data class Prop(val id: Int, val model: Model, val position: V3, val rotation: V3 = V3(),
                val scale: Float = 1f, val lamp: Lamp? = null, val buildRole: BuildRole = BuildRole.DRESSING,
                val actorName: String? = null, val direction: DirectionTag? = null,
                val actorAppearance: String? = null) {
    internal val actorAsset: Asset? get() = (model as? Model.Stock)?.asset?.takeIf { it.family == Family.ACTOR }

    val label get() = when (model) {
        is Model.Stock -> if (model.asset.family == Family.ACTOR && !actorName.isNullOrBlank()) {
            "$actorName · ${model.asset.label}"
        } else model.asset.label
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

data class Camera(
    val position: V3 = V3(0f,1.43f,4.2f), val yaw: Float = 0f, val pitch: Float = 0f, val roll: Float = 0f,
) {
    fun bounded(rollLimit: Float = 30f) = copy(position = V3(
        position.x.coerceIn(-7.5f, 7.5f),
        position.y.coerceIn(.25f, 6f),
        position.z.coerceIn(-7.5f, 9.5f)
    ), roll = roll.coerceIn(-rollLimit, rollLimit))

    companion object {
        fun aimed(position: V3, subject: V3): Camera {
            val direction = subject + position * -1f
            val angles = frustumRayOrientation(direction.x, direction.y, direction.z)
            return Camera(position, angles.yawDeg, angles.pitchDeg)
        }
    }

    fun translate(right: Float, up: Float, forward: Float): Camera {
        val angle = radians(yaw)
        return copy(position = position + V3(right*cos(angle)-forward*sin(angle), up,
            -right*sin(angle)-forward*cos(angle)))
    }
}

data class CameraSetup(val camera: Camera, val focal: Int = 24)

enum class CameraPreset(val label: String) {
    WIDE("大全景"), DIALOGUE("中景对话"), OVER_SHOULDER("过肩特写"), LOW("低机位");

    fun setup(props: List<Prop>): CameraSetup {
        val actors = props.filter { (it.model as? Model.Stock)?.asset?.family == Family.ACTOR }
        val first = actors.firstOrNull()?.position ?: V3(-.7f, 0f, -.5f)
        val second = actors.getOrNull(1)?.position ?: first + V3(1.4f, 0f, 0f)
        val center = (first + second) * .5f
        val wide = Camera.aimed(V3(0f, 2.6f, 8.9f), V3(0f, 1.4f, -2f))
        val setup = when (this) {
            WIDE -> CameraSetup(wide)
            DIALOGUE -> CameraSetup(Camera.aimed(center + V3(.25f, 1.55f, 4.5f), center + V3(y = 1.15f)), 50)
            OVER_SHOULDER -> {
                val dx = second.x - first.x
                val dz = second.z - first.z
                val yaw = frustumRayOrientation(dx, 0f, dz - .001f).yawDeg
                val behind = Camera(first + V3(y = 1.62f), yaw).translate(.36f, 0f, -1.7f)
                CameraSetup(Camera.aimed(behind.position, second + V3(y = 1.45f)), 85)
            }
            LOW -> CameraSetup(Camera.aimed(center + V3(-2f, .42f, 3.7f), center + V3(0f, 2f, -1.6f)))
        }
        return setup.copy(camera = setup.camera.bounded())
    }
}

enum class LightingPreset(val label: String) {
    THREE_POINT("经典三点"), NOIR("悬疑高反差"), BACKLIT("侧逆轮廓");

    internal fun rig(firstId: Int, target: V3): List<Prop> {
        fun light(index: Int, asset: Asset, offset: V3, kelvin: Int, lumens: Float, beam: LampBeam): Prop {
            val position = target + offset
            val deckHalf = studioDeck.size * .5f
            // Leave room for the fixture housing after it turns toward the subject.
            val insideDeck = V3(
                position.x.coerceIn(-deckHalf.x + .5f, deckHalf.x - .5f),
                position.y.coerceIn(1.8f, 6f),
                position.z.coerceIn(studioDeck.center.z - deckHalf.z + .5f, studioDeck.center.z + deckHalf.z - .5f)
            )
            val fixture = stock(firstId + index, asset, insideDeck)
            val lamp = checkNotNull(fixture.lamp).copy(intensity = lumens, temperature = kelvin, beam = beam)
            return fixture.copy(lamp = lamp).aimedLight(target)
        }
        return when (this) {
            THREE_POINT -> listOf(
                light(0, Asset.AMBER, V3(-3.2f, 2f, 3.2f), 3200, 20000f, LampBeam.STANDARD),
                light(1, Asset.SOFT, V3(3.2f, 1.4f, 3.2f), 5200, 8500f, LampBeam.SOFT),
                light(2, Asset.CYAN, V3(.8f, 3.4f, -3.2f), 7600, 15000f, LampBeam.STANDARD),
            )
            NOIR -> listOf(
                light(0, Asset.AMBER, V3(-3.6f, 2.1f, 1.7f), 3200, 24500f, LampBeam.HARD),
                light(1, Asset.CYAN, V3(2f, 3.3f, -3.3f), 7600, 19500f, LampBeam.HARD),
                light(2, Asset.SOFT, V3(.1f, 1.15f, 4f), 5200, 1400f, LampBeam.SOFT),
            )
            BACKLIT -> listOf(
                light(0, Asset.AMBER, V3(-3.1f, 2f, -3.3f), 3400, 22000f, LampBeam.STANDARD),
                light(1, Asset.CYAN, V3(3.1f, 3f, -2.9f), 7600, 23000f, LampBeam.STANDARD),
                light(2, Asset.SOFT, V3(.1f, 1.15f, 4f), 5200, 5400f, LampBeam.SOFT),
            )
        }
    }
}

private fun actorLightTarget(actor: Prop): V3 = actor.position.copy(y = propBounds(actor).center.y)

internal fun primaryActorLightTarget(props: List<Prop>): V3? =
    props.firstOrNull { it.actorAsset != null }?.let(::actorLightTarget)

internal fun lightingSubjectCenter(props: List<Prop>): V3 {
    val actors = props.asSequence().filter { it.actorAsset != null }.take(2).toList()
    val first = actors.firstOrNull()?.let(::actorLightTarget)
    if (first != null) return actors.getOrNull(1)?.let { (first + actorLightTarget(it)) * .5f } ?: first
    val hero = props.firstOrNull { it.buildRole == BuildRole.HERO && it.lamp == null } ?: sceneHero(props)
    return hero?.let { propBounds(it).center } ?: V3(y = 1.2f)
}

internal fun Prop.aimedLight(target: V3): Prop {
    if (lamp == null || position == target || !target.x.isFinite() || !target.y.isFinite() || !target.z.isFinite()) return this
    val aim = Camera.aimed(position, target)
    return copy(rotation = rotation.copy(x = SliderMath.clampPitch(aim.pitch), y = SliderMath.normalizeYaw(aim.yaw)))
}

enum class Shot(val label: String) { DOLLY("推近"), TRUCK("横移"), CRANE("升摇"), ORBIT("环绕"), PAN("摇镜") }

fun shotPose(shot: Shot, start: Camera, t: Float): Camera {
    val u = t.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    return when (shot) {
        Shot.DOLLY -> start.translate(0f,0f,1.15f*u)
        Shot.TRUCK -> start.translate(1.45f*u,0f,0f)
        Shot.PAN -> start.copy(yaw = start.yaw + 32f * u)
        Shot.CRANE -> start.translate(0f,.82f*u,.28f*u).copy(pitch = start.pitch - 10f*u)
        Shot.ORBIT -> {
            val angle = radians(32f*u)
            val p = start.position
            start.copy(position = V3(p.x*cos(angle)+p.z*sin(angle), p.y, p.z*cos(angle)-p.x*sin(angle)),
                yaw = start.yaw + 32f*u)
        }
    }
}
