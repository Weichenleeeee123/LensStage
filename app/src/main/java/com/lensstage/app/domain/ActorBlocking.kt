package com.lensstage.app.domain

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private const val DEFAULT_RENDER_WIDTH = 1024
private const val DEFAULT_RENDER_HEIGHT = 576
internal const val MIN_ACTOR_DEPTH_METERS = 0.1f
private const val MIN_VISIBLE_PIXELS = 30

data class ProjectedJoint(
    val name: String,
    val x: Float,
    val y: Float,
    val depthMeters: Float,
    val visible: Boolean = true,
)

data class ActorSkeleton2D(
    val actorId: Int,
    val propId: Int,
    val asset: Asset,
    val actorName: String?,
    val joints: List<ProjectedJoint>,
    val edges: List<Pair<Int, Int>>,
    val figureIndex: Int = 0,
)

data class ScreenBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
)

data class ActorBlocking(
    val slot: String,
    val propId: Int,
    val asset: Asset,
    val label: String,
    val actorName: String?,
    val bounds: ScreenBounds,
    val depthMeters: Float,
    val side: String,
    val plane: String,
    val poseDescription: String,
    val armDirection: String? = null,
    val occludedTorso: Boolean = false,
    val actorAppearance: String? = null,
    val feetVisible: Boolean = false,
    val distantSmall: Boolean = false,
)

data class BlockingReport(
    val actors: List<ActorBlocking>,
    val skeletons: List<ActorSkeleton2D>,
)

private data class RigSpec(
    val hip: V3,
    val shoulder: V3,
    val faceYawDeg: Float,
    val elbows: Pair<V3, V3>,
    val wrists: Pair<V3, V3>,
    val knees: Pair<V3, V3>,
    val ankles: Pair<V3, V3>,
)

internal val SKELETON_JOINT_NAMES: List<String> = listOf(
    "head", "neck", "pelvis",
    "shoulder0", "hip0", "elbow0", "wrist0", "knee0", "ankle0",
    "shoulder1", "hip1", "elbow1", "wrist1", "knee1", "ankle1",
)

internal val SKELETON_EDGES: List<Pair<Int, Int>> = listOf(
    0 to 1, 1 to 2,
    1 to 3, 3 to 5, 5 to 6,
    1 to 9, 9 to 11, 11 to 12,
    2 to 4, 4 to 7, 7 to 8,
    2 to 10, 10 to 13, 13 to 14,
)

private val ACTOR_RIGS: Map<Asset, RigSpec> = mapOf(
    Asset.STANDOFF to RigSpec(
        hip = V3(0f, .95f, 0f),
        shoulder = V3(0f, 1.44f, .02f),
        faceYawDeg = 0f,
        elbows = V3(-.31f, 1.18f, .04f) to V3(.32f, 1.19f, .08f),
        wrists = V3(-.28f, .99f, .16f) to V3(.23f, 1.02f, .24f),
        knees = V3(-.19f, .53f, .08f) to V3(.18f, .56f, -.08f),
        ankles = V3(-.25f, .10f, .07f) to V3(.23f, .10f, -.18f),
    ),
    Asset.GLANCE to RigSpec(
        hip = V3(0f, .97f, 0f),
        shoulder = V3(-.04f, 1.45f, .02f),
        faceYawDeg = 63f,
        elbows = V3(-.33f, 1.28f, -.09f) to V3(.24f, 1.20f, .14f),
        wrists = V3(-.48f, 1.12f, -.16f) to V3(.08f, 1.13f, .32f),
        knees = V3(-.13f, .54f, -.10f) to V3(.17f, .55f, .13f),
        ankles = V3(-.18f, .10f, -.21f) to V3(.15f, .10f, .25f),
    ),
    Asset.REACH to RigSpec(
        hip = V3(0f, .96f, 0f),
        shoulder = V3(.08f, 1.43f, .09f),
        faceYawDeg = -15f,
        elbows = V3(-.33f, 1.22f, -.06f) to V3(.40f, 1.69f, .18f),
        wrists = V3(-.42f, 1.03f, -.15f) to V3(.49f, 1.93f, .31f),
        knees = V3(-.18f, .52f, -.09f) to V3(.19f, .53f, .12f),
        ankles = V3(-.25f, .10f, -.16f) to V3(.24f, .10f, .23f),
    ),
    Asset.SPRINT to RigSpec(
        hip = V3(0f, .89f, 0f),
        shoulder = V3(0f, 1.29f, .29f),
        faceYawDeg = 0f,
        elbows = V3(-.30f, 1.14f, .50f) to V3(.29f, 1.10f, -.03f),
        wrists = V3(-.27f, 1.36f, .61f) to V3(.21f, .99f, -.24f),
        knees = V3(-.13f, .80f, .45f) to V3(.14f, .50f, -.22f),
        ankles = V3(-.14f, .43f, .60f) to V3(.14f, .10f, -.53f),
    ),
    Asset.STOOP to RigSpec(
        hip = V3(0f, .81f, 0f),
        shoulder = V3(0f, .96f, .47f),
        faceYawDeg = 0f,
        elbows = V3(-.28f, .75f, .62f) to V3(.27f, .76f, .40f),
        wrists = V3(-.24f, .45f, .64f) to V3(.24f, .64f, .23f),
        knees = V3(-.14f, .44f, .19f) to V3(.15f, .46f, .22f),
        ankles = V3(-.19f, .10f, -.06f) to V3(.20f, .10f, .08f),
    ),
    Asset.SEATED to RigSpec(
        hip = V3(0f, .62f, -.06f),
        shoulder = V3(0f, 1.10f, -.11f),
        faceYawDeg = -18f,
        elbows = V3(-.28f, .88f, .06f) to V3(.27f, .88f, .07f),
        wrists = V3(-.15f, .71f, .24f) to V3(.12f, .70f, .26f),
        knees = V3(-.14f, .54f, .35f) to V3(.14f, .53f, .37f),
        ankles = V3(-.16f, .10f, .35f) to V3(.18f, .10f, .41f),
    ),
    Asset.KNEEL to RigSpec(
        hip = V3(0f, .49f, -.03f),
        shoulder = V3(0f, .96f, -.09f),
        faceYawDeg = 12f,
        elbows = V3(-.30f, .82f, .10f) to V3(.31f, .86f, .08f),
        wrists = V3(-.29f, .97f, .29f) to V3(.30f, 1.06f, .25f),
        knees = V3(-.14f, .13f, .24f) to V3(.14f, .13f, .22f),
        ankles = V3(-.15f, .10f, -.27f) to V3(.14f, .10f, -.30f),
    ),
)

private fun localJoints(spec: RigSpec): List<V3> {
    val delta = spec.shoulder + spec.hip * -1f
    val len = sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z).coerceAtLeast(1e-5f)
    val spine = delta * (1f / len)
    val head = spec.shoulder + spine * .208f
    val shoulder0 = spec.shoulder + V3(-.162f, -.045f, 0f)
    val shoulder1 = spec.shoulder + V3(.162f, -.045f, 0f)
    val hip0 = spec.hip + V3(-.095f, -.025f, 0f)
    val hip1 = spec.hip + V3(.095f, -.025f, 0f)
    return listOf(
        head, spec.shoulder, spec.hip,
        shoulder0, hip0, spec.elbows.first, spec.wrists.first, spec.knees.first, spec.ankles.first,
        shoulder1, hip1, spec.elbows.second, spec.wrists.second, spec.knees.second, spec.ankles.second,
    )
}

internal fun viewMatrix(camera: Camera): Mat4 {
    val rot = Mat4.rotateEulerDeg(camera.pitch, camera.yaw, camera.roll).m
    val p = camera.position
    val tx = -(rot[0] * p.x + rot[1] * p.y + rot[2] * p.z)
    val ty = -(rot[4] * p.x + rot[5] * p.y + rot[6] * p.z)
    val tz = -(rot[8] * p.x + rot[9] * p.y + rot[10] * p.z)
    return Mat4(
        floatArrayOf(
            rot[0], rot[4], rot[8], 0f,
            rot[1], rot[5], rot[9], 0f,
            rot[2], rot[6], rot[10], 0f,
            tx, ty, tz, 1f,
        )
    )
}

internal fun perspectiveMatrix(fovYDeg: Float, aspect: Float, near: Float, far: Float): Mat4 {
    val f = (1.0 / tan(Math.toRadians(fovYDeg.toDouble()) * 0.5)).toFloat()
    val rangeInv = 1f / (near - far)
    return Mat4(
        floatArrayOf(
            f / aspect, 0f, 0f, 0f,
            0f, f, 0f, 0f,
            0f, 0f, (near + far) * rangeInv, -1f,
            0f, 0f, 2f * far * near * rangeInv, 0f,
        )
    )
}

internal data class ProjectedPoint(val x: Float, val y: Float, val depthMeters: Float)

internal fun projectPoint(view: Mat4, proj: Mat4, world: V3, width: Int, height: Int): ProjectedPoint? {
    val vx = view.transformX(world.x, world.y, world.z)
    val vy = view.transformY(world.x, world.y, world.z)
    val vz = view.transformZ(world.x, world.y, world.z)
    val depth = -vz
    if (depth <= 1e-4f) return null
    val pm = proj.m
    val cx = pm[0] * vx + pm[4] * vy + pm[8] * vz + pm[12]
    val cy = pm[1] * vx + pm[5] * vy + pm[9] * vz + pm[13]
    val cw = pm[3] * vx + pm[7] * vy + pm[11] * vz + pm[15]
    if (abs(cw) < 1e-5f) return null
    val ndcX = cx / cw
    val ndcY = cy / cw
    return ProjectedPoint(
        x = (0.5f + ndcX * 0.5f) * width,
        y = (0.5f - ndcY * 0.5f) * height,
        depthMeters = depth,
    )
}

private fun propModelMatrix(prop: Prop): Mat4 =
    Mat4.translate(prop.position.x, prop.position.y, prop.position.z) *
        Mat4.rotateEulerDeg(prop.rotation.x, prop.rotation.y, prop.rotation.z) *
        Mat4.scale(prop.scale, prop.scale, prop.scale)

private data class FigureInstance(
    val actorId: Int,
    val figureIndex: Int,
    val prop: Prop,
    val asset: Asset,
    val rigAsset: Asset,
    val worldMatrix: Mat4,
    val faceYawDeg: Float,
    val localBounds: Pair<V3, V3>,
)

private fun expandActorFigures(props: List<Prop>): List<FigureInstance> {
    val result = mutableListOf<FigureInstance>()
    var actorId = 0
    for (prop in props) {
        val asset = prop.actorAsset ?: continue
        actorId++
        val base = propModelMatrix(prop)
        if (asset == Asset.BACK_TO_BACK) {
            val standoff = ACTOR_RIGS.getValue(Asset.STANDOFF)
            for ((index, sign) in listOf(-1f, 1f).withIndex()) {
                val sub = base * Mat4.translate(sign * .18f, 0f, 0f) * Mat4.rotateEulerDeg(0f, sign * 90f, 0f)
                result += FigureInstance(
                    actorId = actorId,
                    figureIndex = index,
                    prop = prop,
                    asset = asset,
                    rigAsset = Asset.STANDOFF,
                    worldMatrix = sub,
                    faceYawDeg = standoff.faceYawDeg,
                    localBounds = stockLocalBounds(Asset.STANDOFF),
                )
            }
        } else {
            val spec = ACTOR_RIGS.getValue(asset)
            result += FigureInstance(
                actorId = actorId,
                figureIndex = 0,
                prop = prop,
                asset = asset,
                rigAsset = asset,
                worldMatrix = base,
                faceYawDeg = spec.faceYawDeg,
                localBounds = stockLocalBounds(asset),
            )
        }
    }
    return result
}

internal fun actorSkeletons(
    props: List<Prop>,
    camera: Camera,
    focalMm: Int,
    width: Int = DEFAULT_RENDER_WIDTH,
    height: Int = DEFAULT_RENDER_HEIGHT,
): List<ActorSkeleton2D> {
    val view = viewMatrix(camera)
    val proj = perspectiveMatrix(verticalFov(focalMm), width.toFloat() / height, CAMERA_NEAR, CAMERA_FAR)
    return expandActorFigures(props).mapNotNull { fig ->
        val spec = ACTOR_RIGS.getValue(fig.rigAsset)
        val centerLocal = spec.hip
        val centerWorld = V3(
            fig.worldMatrix.transformX(centerLocal.x, centerLocal.y, centerLocal.z),
            fig.worldMatrix.transformY(centerLocal.x, centerLocal.y, centerLocal.z),
            fig.worldMatrix.transformZ(centerLocal.x, centerLocal.y, centerLocal.z),
        )
        val centerDepth = -(view.transformZ(centerWorld.x, centerWorld.y, centerWorld.z))
        if (centerDepth <= MIN_ACTOR_DEPTH_METERS) return@mapNotNull null

        val projected = localJoints(spec).mapIndexed { idx, local ->
            val world = V3(
                fig.worldMatrix.transformX(local.x, local.y, local.z),
                fig.worldMatrix.transformY(local.x, local.y, local.z),
                fig.worldMatrix.transformZ(local.x, local.y, local.z),
            )
            val pt = projectPoint(view, proj, world, width, height)
            if (pt == null || pt.depthMeters <= MIN_ACTOR_DEPTH_METERS) {
                ProjectedJoint(SKELETON_JOINT_NAMES[idx], Float.NaN, Float.NaN, -1f, visible = false)
            } else {
                ProjectedJoint(SKELETON_JOINT_NAMES[idx], pt.x, pt.y, pt.depthMeters, visible = true)
            }
        }
        if (projected.none { it.depthMeters > MIN_ACTOR_DEPTH_METERS }) return@mapNotNull null
        ActorSkeleton2D(
            actorId = fig.actorId,
            propId = fig.prop.id,
            asset = fig.asset,
            actorName = fig.prop.actorName,
            joints = projected,
            edges = SKELETON_EDGES,
            figureIndex = fig.figureIndex,
        )
    }
}

internal fun analyzeBlocking(
    props: List<Prop>,
    camera: Camera,
    focalMm: Int,
    aspectScope: Boolean = false,
    width: Int = DEFAULT_RENDER_WIDTH,
    height: Int = DEFAULT_RENDER_HEIGHT,
    measuredBounds: Map<Int, ScreenBounds>? = null,
    jointVisibility: Map<Pair<Int, Int>, BooleanArray>? = null,
    visiblePixels: Map<Int, Int>? = null,
): BlockingReport {
    val view = viewMatrix(camera)
    val proj = perspectiveMatrix(verticalFov(focalMm), width.toFloat() / height, CAMERA_NEAR, CAMERA_FAR)
    val figures = expandActorFigures(props)
    val yawRad = radians(camera.yaw)
    val matte = if (aspectScope) scopeBarPixels(width, height) else 0
    val minYAllowed = (matte.toFloat() / height) * 100f
    val maxYAllowed = ((height - matte).toFloat() / height) * 100f

    val candidates = mutableListOf<Pair<ActorBlocking, ActorSkeleton2D>>()
    for (fig in figures) {
        val pixels = visiblePixels?.get(fig.actorId)
        if (pixels != null && pixels < MIN_VISIBLE_PIXELS) continue

        val spec = ACTOR_RIGS.getValue(fig.rigAsset)
        val centerLocal = spec.hip
        val centerWorld = V3(
            fig.worldMatrix.transformX(centerLocal.x, centerLocal.y, centerLocal.z),
            fig.worldMatrix.transformY(centerLocal.x, centerLocal.y, centerLocal.z),
            fig.worldMatrix.transformZ(centerLocal.x, centerLocal.y, centerLocal.z),
        )
        val centerDepth = -(view.transformZ(centerWorld.x, centerWorld.y, centerWorld.z))
        if (centerDepth <= MIN_ACTOR_DEPTH_METERS) continue

        val visMask = jointVisibility?.get(fig.actorId to fig.figureIndex)
        val rawJoints = localJoints(spec)
        val projectedJoints = ArrayList<ProjectedJoint>(rawJoints.size)
        for (idx in rawJoints.indices) {
            val local = rawJoints[idx]
            val world = V3(
                fig.worldMatrix.transformX(local.x, local.y, local.z),
                fig.worldMatrix.transformY(local.x, local.y, local.z),
                fig.worldMatrix.transformZ(local.x, local.y, local.z),
            )
            val pt = projectPoint(view, proj, world, width, height)
            if (pt == null || pt.depthMeters <= MIN_ACTOR_DEPTH_METERS) {
                projectedJoints += ProjectedJoint(SKELETON_JOINT_NAMES[idx], Float.NaN, Float.NaN, -1f, visible = false)
            } else {
                val inFrame = pt.x in 0f..width.toFloat() && pt.y in matte.toFloat()..(height - matte).toFloat()
                val visible = inFrame && (visMask?.getOrNull(idx) ?: true)
                projectedJoints += ProjectedJoint(SKELETON_JOINT_NAMES[idx], pt.x, pt.y, pt.depthMeters, visible)
            }
        }
        if (projectedJoints.none { it.depthMeters > MIN_ACTOR_DEPTH_METERS }) continue

        val geometricBounds = computeGeometricBounds(
            fig, projectedJoints, view, proj, width, height, minYAllowed, maxYAllowed
        ) ?: continue
        val measured = measuredBounds?.get(fig.actorId)
        val resolvedBounds = when {
            measured == null -> geometricBounds
            fig.asset == Asset.BACK_TO_BACK -> intersectBounds(geometricBounds, measured) ?: geometricBounds
            else -> clampBounds(measured, minYAllowed, maxYAllowed) ?: continue
        }

        val anyJointInFrame = projectedJoints.any {
            it.depthMeters > MIN_ACTOR_DEPTH_METERS &&
                it.x in 0f..width.toFloat() &&
                it.y in matte.toFloat()..(height - matte).toFloat()
        }
        if (!anyJointInFrame && measured == null) continue
        if (visiblePixels != null && jointVisibility != null && projectedJoints.none { it.visible }) continue

        val rightOffset = (centerWorld.x - camera.position.x) * cos(yawRad) - (centerWorld.z - camera.position.z) * sin(yawRad)
        val side = when {
            rightOffset < -.35f -> "left"
            rightOffset > .35f -> "right"
            else -> "center"
        }
        val plane = when {
            centerDepth < 2.5f -> "foreground"
            centerDepth < 5f -> "midground"
            else -> "background"
        }

        val armDirection = if (fig.rigAsset == Asset.REACH) computeReachArmDirection(projectedJoints) else null
        val pelvis = projectedJoints[2]
        val pelvisInFrame = pelvis.depthMeters > MIN_ACTOR_DEPTH_METERS &&
            pelvis.x in 0f..width.toFloat() &&
            pelvis.y in matte.toFloat()..(height - matte).toFloat()
        val occludedTorso = visMask != null &&
            pelvisInFrame &&
            projectedJoints[0].visible &&
            !projectedJoints[2].visible &&
            !projectedJoints[7].visible &&
            !projectedJoints[13].visible
        val feetVisible = fig.rigAsset != Asset.SEATED &&
            fig.rigAsset != Asset.KNEEL &&
            projectedJoints[8].visible &&
            projectedJoints[14].visible
        val distantSmall = plane == "background" && (resolvedBounds.maxY - resolvedBounds.minY) < 22f
        val facingText = describeFacing(fig.worldMatrix, fig.faceYawDeg, centerWorld, camera.position, fig.rigAsset)
        val poseDesc = describePose(fig.rigAsset, facingText, occludedTorso, feetVisible, distantSmall, plane)

        val baseLabel = if (fig.asset == Asset.BACK_TO_BACK) {
            val base = fig.prop.actorName?.takeIf(String::isNotBlank)?.let { "$it · 背对" } ?: Asset.BACK_TO_BACK.label
            "$base ${fig.figureIndex + 1}"
        } else {
            fig.prop.label
        }
        val actorLabel = if (fig.prop.actorName.isNullOrBlank()) null else baseLabel

        val blocking = ActorBlocking(
            slot = "",
            propId = fig.prop.id,
            asset = fig.asset,
            label = baseLabel,
            actorName = actorLabel,
            bounds = resolvedBounds,
            depthMeters = centerDepth,
            side = side,
            plane = plane,
            poseDescription = poseDesc,
            armDirection = armDirection,
            occludedTorso = occludedTorso,
            actorAppearance = fig.prop.actorAppearance?.takeIf(String::isNotBlank),
            feetVisible = feetVisible,
            distantSmall = distantSmall,
        )
        val skeleton = ActorSkeleton2D(
            actorId = fig.actorId,
            propId = fig.prop.id,
            asset = fig.asset,
            actorName = fig.prop.actorName,
            joints = projectedJoints,
            edges = SKELETON_EDGES,
            figureIndex = fig.figureIndex,
        )
        candidates += blocking to skeleton
    }

    val slotted = candidates.mapIndexed { index, (actor, skel) ->
        actor.copy(slot = slotName(index)) to skel
    }
    return BlockingReport(
        actors = slotted.map { it.first },
        skeletons = slotted.map { it.second },
    )
}

private fun slotName(index: Int): String =
    if (index < 26) ('A' + index).toString() else "A${index + 1}"

private fun computeGeometricBounds(
    fig: FigureInstance,
    joints: List<ProjectedJoint>,
    view: Mat4,
    proj: Mat4,
    width: Int,
    height: Int,
    minYAllowed: Float,
    maxYAllowed: Float,
): ScreenBounds? {
    var minX = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY

    val (bMin, bMax) = fig.localBounds
    for (x in listOf(bMin.x, bMax.x)) for (y in listOf(bMin.y, bMax.y)) for (z in listOf(bMin.z, bMax.z)) {
        val world = V3(
            fig.worldMatrix.transformX(x, y, z),
            fig.worldMatrix.transformY(x, y, z),
            fig.worldMatrix.transformZ(x, y, z),
        )
        val pt = projectPoint(view, proj, world, width, height) ?: continue
        if (pt.depthMeters <= MIN_ACTOR_DEPTH_METERS) continue
        minX = minOf(minX, pt.x / width * 100f)
        maxX = maxOf(maxX, pt.x / width * 100f)
        minY = minOf(minY, pt.y / height * 100f)
        maxY = maxOf(maxY, pt.y / height * 100f)
    }

    for (joint in joints) {
        if (joint.depthMeters <= MIN_ACTOR_DEPTH_METERS || !joint.x.isFinite() || !joint.y.isFinite()) continue
        minX = minOf(minX, joint.x / width * 100f)
        maxX = maxOf(maxX, joint.x / width * 100f)
        minY = minOf(minY, joint.y / height * 100f)
        maxY = maxOf(maxY, joint.y / height * 100f)
    }
    if (!minX.isFinite() || !maxX.isFinite() || !minY.isFinite() || !maxY.isFinite()) return null
    return clampBounds(ScreenBounds(minX, maxX, minY, maxY), minYAllowed, maxYAllowed)
}

private fun clampBounds(b: ScreenBounds, minYAllowed: Float, maxYAllowed: Float): ScreenBounds? {
    val cMinX = b.minX.coerceIn(0f, 100f)
    val cMaxX = b.maxX.coerceIn(0f, 100f)
    val cMinY = b.minY.coerceIn(minYAllowed, maxYAllowed)
    val cMaxY = b.maxY.coerceIn(minYAllowed, maxYAllowed)
    if (cMaxX - cMinX <= 0.1f || cMaxY - cMinY <= 0.1f) return null
    return ScreenBounds(cMinX, cMaxX, cMinY, cMaxY)
}

private fun intersectBounds(a: ScreenBounds, b: ScreenBounds): ScreenBounds? {
    val minX = maxOf(a.minX, b.minX)
    val maxX = minOf(a.maxX, b.maxX)
    val minY = maxOf(a.minY, b.minY)
    val maxY = minOf(a.maxY, b.maxY)
    if (maxX - minX <= 0.1f || maxY - minY <= 0.1f) return null
    return ScreenBounds(minX, maxX, minY, maxY)
}

private fun computeReachArmDirection(joints: List<ProjectedJoint>): String? {
    fun validArm(arm: Pair<ProjectedJoint, ProjectedJoint>): Boolean =
        arm.first.depthMeters > MIN_ACTOR_DEPTH_METERS &&
            arm.second.depthMeters > MIN_ACTOR_DEPTH_METERS &&
            arm.first.y.isFinite() &&
            arm.second.y.isFinite()
    // Compare left (index 3->6) and right (index 9->12) arms in screen space; smaller y is higher on screen.
    val arm0 = joints[3] to joints[6]
    val arm1 = joints[9] to joints[12]
    val valid0 = validArm(arm0)
    val valid1 = validArm(arm1)
    if (!valid0 && !valid1) return null
    val raised = when {
        valid0 && valid1 -> if ((arm1.first.y - arm1.second.y) >= (arm0.first.y - arm0.second.y)) arm1 else arm0
        valid1 -> arm1
        else -> arm0
    }
    val other = if (raised === arm1) arm0 else arm1
    val otherDown = validArm(other) && other.second.y > other.first.y
    val dx = raised.second.x - raised.first.x
    val dy = raised.second.y - raised.first.y
    val horiz = when {
        dx < -8f -> "screen LEFT"
        dx > 8f -> "screen RIGHT"
        else -> null
    }
    val main = when {
        dy < -8f && horiz != null -> "One arm reaching diagonally UP toward $horiz"
        dy < -8f -> "One arm reaching straight UP"
        horiz != null -> "One arm reaching out toward $horiz"
        else -> "One arm extended"
    }
    return if (otherDown) "$main, the other arm down" else main
}

private fun describeFacing(
    worldMatrix: Mat4,
    faceYawDeg: Float,
    actorWorld: V3,
    cameraPos: V3,
    rigAsset: Asset,
): String {
    val m = worldMatrix.m
    // Column 2 of worldMatrix is local +Z (actor body forward); column 0 is local +X.
    val fzX = m[8]
    val fzZ = m[10]
    val fLen = sqrt(fzX * fzX + fzZ * fzZ).coerceAtLeast(1e-5f)
    val bodyFwdX = fzX / fLen
    val bodyFwdZ = fzZ / fLen

    val rad = radians(faceYawDeg)
    val localFaceX = sin(rad)
    val localFaceZ = cos(rad)
    val wfX = m[0] * localFaceX + m[8] * localFaceZ
    val wfZ = m[2] * localFaceX + m[10] * localFaceZ
    val wfLen = sqrt(wfX * wfX + wfZ * wfZ).coerceAtLeast(1e-5f)
    val headFwdX = wfX / wfLen
    val headFwdZ = wfZ / wfLen

    val toCamX = cameraPos.x - actorWorld.x
    val toCamZ = cameraPos.z - actorWorld.z
    val camLen = sqrt(toCamX * toCamX + toCamZ * toCamZ).coerceAtLeast(1e-5f)
    val camDirX = toCamX / camLen
    val camDirZ = toCamZ / camLen

    val bodyDot = bodyFwdX * camDirX + bodyFwdZ * camDirZ
    val headDot = headFwdX * camDirX + headFwdZ * camDirZ

    if (rigAsset == Asset.GLANCE) {
        return when {
            bodyDot < -0.2f -> "looking back over shoulder toward camera"
            headDot > 0.35f -> "turning head toward camera"
            else -> "glancing sideways"
        }
    }
    return when {
        headDot > 0.45f -> "facing camera"
        headDot < -0.45f -> "facing away from camera"
        else -> "turned three-quarters"
    }
}

private fun describePose(
    rigAsset: Asset,
    facingText: String,
    occludedTorso: Boolean,
    feetVisible: Boolean,
    distantSmall: Boolean,
    plane: String,
): String {
    val subject = if (distantSmall) "Small distant adult" else "Adult"
    val base = when (rigAsset) {
        Asset.STANDOFF -> "$subject standing upright with arms relaxed at sides, $facingText."
        Asset.GLANCE -> "$subject standing, $facingText."
        Asset.REACH -> "$subject standing with feet apart, $facingText."
        Asset.SPRINT -> "$subject running forward mid-stride, $facingText."
        Asset.STOOP -> "$subject stooping forward toward the ground, $facingText."
        Asset.SEATED -> if (distantSmall) "Small distant seated adult, $facingText." else "Seated adult, $facingText."
        Asset.KNEEL -> if (distantSmall) "Small distant kneeling adult low to the ground, $facingText." else "Kneeling adult low to the ground, $facingText."
        Asset.BACK_TO_BACK -> "$subject standing with feet apart, $facingText."
        else -> "$subject standing, $facingText."
    }
    return buildList {
        add(base)
        if (occludedTorso) add("Keep foreground occlusion in front of this actor's lower torso.")
        else if (feetVisible) add("Full body, both feet visible.")
        if (rigAsset == Asset.KNEEL && plane == "background") {
            add("Keep the kneeling person right here, no duplicate in the foreground.")
        }
    }.joinToString(" ")
}

internal fun ScreenBounds.formatPercent(): String =
    String.format(Locale.ROOT, "x=%.1f..%.1f%%, y=%.1f..%.1f%%", minX, maxX, minY, maxY)
