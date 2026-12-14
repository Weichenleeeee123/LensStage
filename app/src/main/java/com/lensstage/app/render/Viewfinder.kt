package com.lensstage.app.render

import android.util.Log
import com.lensstage.app.domain.finderBounds
import com.lensstage.app.platform.TrackedDevice
import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.CAMERA_FAR
import com.lensstage.app.domain.CAMERA_NEAR
import com.lensstage.app.domain.scopeBarHeight
import com.lensstage.app.domain.verticalFov
import com.lensstage.app.platform.FramingPose
import com.lensstage.app.state.differsFrom
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3

private const val SCREEN_W = 0.76f
private const val SCREEN_H = 0.4275f
internal const val MONITOR_OFFSET_X = -.61f
internal const val MONITOR_TOE_IN_YAW = 20.6f
internal val viewfinderAntiAliasing = AntiAliasingMode.MSAA_2X

/** A visible monitor keeps its last frame and coalesces edits into at most 20 captures per second. */
internal class ViewfinderCaptureCadence {
    private var dirty = true
    private var lastCapture: Long? = null
    private var shownAt: Long? = null
    private var settleAt: Long? = null
    var visible = false
        private set

    fun show(visible: Boolean) {
        if (visible && !this.visible) {
            shownAt = null
            settleAt = null
            invalidate()
        }
        this.visible = visible
    }

    fun invalidate() { dirty = true }

    fun takeCapture(nowNanos: Long): Boolean {
        if (!visible) return false
        val settling = settleAt?.let { nowNanos >= it } == true
        if (!dirty && !settling) return false
        // Give the spatial runtime time to apply the final stage scale and light intensities.
        val shown = shownAt ?: nowNanos.also { shownAt = it }
        if (nowNanos - shown < 100_000_000L || lastCapture?.let { nowNanos - it < 50_000_000L } == true) return false
        // A stationary first frame can precede the runtime's light upload. Refresh once
        // after the first capture, sharing the same throttle as motion and edits.
        if (settling) settleAt = null
        if ((lastCapture ?: Long.MIN_VALUE) < shown) settleAt = nowNanos + 300_000_000L
        lastCapture = nowNanos
        dirty = false
        return true
    }
}

internal fun viewfinderPoseChanged(old: Camera?, pose: Camera) = old == null || pose.differsFrom(old, .006f, .2f)

/** Pitch, then local roll, under the yaw rig. Matches GuideGeometry.transform's Y · X · Z order. */
internal fun opticalPitchRoll(pitch: Float, roll: Float) =
    EulerAngles(pitch, 0f, 0f).toQuat() * EulerAngles(0f, 0f, roll).toQuat()

/** The optical camera and its subjects share set coordinates, independently of the immersion transform. */
internal class Viewfinder(
    val root: Entity,
    private val set: Entity,
    private val tabletop: Boolean = false
) : AutoCloseable {
    private val resources = mutableListOf<Resource>()
    private val camera = SceneCaptureComponent()
    private var focal = 0
    private var lastPose: Camera? = null
    private lateinit var cameraYaw: Entity
    private lateinit var observer: Entity
    private var screenGroup: Entity? = null
    private var outlineRig: Entity? = null
    private val ticks = mutableListOf<Entity>()
    private var outlineSpec: Pair<Int, Boolean>? = null
    private var outlineWanted = false
    private var scopeGroup: Entity? = null
    private var flashPlane: Entity? = null
    private var flashMat: UnlitMaterial? = null
    private val cadence = ViewfinderCaptureCadence()
    private var msaaEnabled = false
    private var scopeState = false
    private var lastMount: FramingPose? = null

    fun initialize() {
        val target = own(
            TextureResource.createRenderTexture(
                if (tabletop) RenderTextureDescriptor(512, 288, TexturePixelFormat.RGBA8_UNORM)
                else RenderTextureDescriptor(1024, 576, TexturePixelFormat.RGBA8_UNORM),
                "LensStage optical frame"
            )
        )
        cameraYaw = child(set, "Film camera rig", Vector3(0f))
        observer = child(cameraYaw, "Film camera", Vector3(0f))
        observer.components.set(camera)
        camera.cameraPoseMode = SceneCaptureCameraPoseMode.ENTITY_TRANSFORM
        camera.filterMode = SceneCaptureFilterMode.INCLUDE_RENDER_LIST_ONLY
        camera.addEntityToRenderList(set, true)
        // The capture otherwise omits the environment light that fills the stage's shadows.
        camera.useGlobalIBL = true
        camera.shadowingEnabled = tabletop
        camera.backgroundColor = Color4(.025f, .03f, .04f, 1f)
        camera.captureMode = SceneCaptureMode.MANUAL
        msaaEnabled = !tabletop && runCatching {
            camera.antiAliasingMode = viewfinderAntiAliasing
            check(camera.setColorRenderTarget(target))
            check(camera.antiAliasingMode == viewfinderAntiAliasing)
        }.onFailure { Log.w("LensStageViewfinder", "MSAA unavailable, using single-sample capture", it) }.isSuccess
        if (!msaaEnabled) {
            if (!tabletop) disableMsaa()
            check(camera.setColorRenderTarget(target))
        }
        Log.i("LensStageViewfinder", "Capture mode=MANUAL tabletop=$tabletop msaa2x=$msaaEnabled shadows=$tabletop")

        val group = child(root, "Cinema monitor group",
            if (tabletop) Vector3(.24f, .23f, .18f) else Vector3(MONITOR_OFFSET_X, 1.61f, -1.68f))
        if (tabletop) group.components.get<TransformComponent>()!!.setScaleVector(Vector3(.58f / SCREEN_W))
        group.enabled = false
        screenGroup = group

        val screen = child(group, "Cinema monitor", Vector3(0f, 0f, 0f))
        val film = own(UnlitMaterial.create()).apply {
            // SceneCapture already tone maps its output. Display it without a second pass.
            setApplyToneMapping(false)
            setBaseColor(Color4.WHITE)
            setBaseColorTextureParameter(MaterialTextureParameter(target))
        }
        val screenMesh = own(MeshResource.createPlane(SCREEN_W, SCREEN_H))
        screen.components.set(ModelComponent(screenMesh, film))

        val unit = own(MeshResource.createBox(Vector3(1f)))
        val bezelMat = own(UnlitMaterial.create()).apply {
            setApplyToneMapping(false)
            setBaseColor(Color4(0.075f, 0.095f, 0.11f, 1f))
        }
        val chamferMat = own(UnlitMaterial.create()).apply {
            setApplyToneMapping(false)
            setBaseColor(Color4(0.32f, 0.40f, 0.41f, 1f))
        }
        val thirdsMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4(0.55f, 0.62f, 0.60f, 0.30f))
        }
        val cornerMat = own(UnlitMaterial.create()).apply {
            setApplyToneMapping(false)
            setBaseColor(Color4(0.84f, 0.96f, 0.90f, 1f))
        }
        val scopeMaskMat = own(UnlitMaterial.create()).apply {
            setApplyToneMapping(false)
            setBaseColor(Color4(0f, 0f, 0f, 1f))
        }
        val scopeLineMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4(0.72f, 0.92f, 0.83f, 0.72f))
        }

        fun bar(parent: Entity, name: String, x: Float, y: Float, z: Float, w: Float, h: Float, d: Float, mat: UnlitMaterial) {
            val e = child(parent, name, Vector3(x, y, z))
            e.components.get<TransformComponent>()!!.setScaleVector(Vector3(w, h, d))
            e.components.set(ModelComponent(unit, mat))
        }

        if (!tabletop) {
            val rig = child(root, "Optical framing marks", Vector3(0f))
            rig.enabled = false
            outlineRig = rig
            val ink = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
                setDepthTest(false)
                setDepthWrite(false)
                setApplyToneMapping(false)
                setBaseColor(Color4(.78f, .99f, .89f, .88f))
            }
            repeat(8) {
                ticks += child(rig, "Frame corner $it", Vector3(0f)).apply {
                    components.set(ModelComponent(unit, ink))
                }
            }
        }

        // Matte dark-metal outer cinema monitor housing & bezel
        val bezelT = 0.022f
        bar(screen, "Monitor chassis", 0f, 0f, -0.004f, SCREEN_W + bezelT * 2f, SCREEN_H + bezelT * 2f, 0.006f, bezelMat)
        bar(screen, "Bezel top", 0f, SCREEN_H * 0.5f + bezelT * 0.5f, 0.001f, SCREEN_W + bezelT * 2f, bezelT, 0.004f, bezelMat)
        bar(screen, "Bezel bottom", 0f, -SCREEN_H * 0.5f - bezelT * 0.5f, 0.001f, SCREEN_W + bezelT * 2f, bezelT, 0.004f, bezelMat)
        bar(screen, "Bezel left", -SCREEN_W * 0.5f - bezelT * 0.5f, 0f, 0.001f, bezelT, SCREEN_H, 0.004f, bezelMat)
        bar(screen, "Bezel right", SCREEN_W * 0.5f + bezelT * 0.5f, 0f, 0.001f, bezelT, SCREEN_H, 0.004f, bezelMat)

        // Subtle inner chamfer lines around active image area
        for (side in listOf(-1f, 1f)) {
            bar(screen, "Chamfer H", 0f, side * SCREEN_H * 0.5f, 0.0018f, SCREEN_W, 0.002f, 0.0005f, chamferMat)
            bar(screen, "Chamfer V", side * SCREEN_W * 0.5f, 0f, 0.0018f, 0.002f, SCREEN_H, 0.0005f, chamferMat)
        }

        // Restrained rule-of-thirds guides
        for (side in listOf(-1f, 1f)) {
            bar(screen, "Third V", side * SCREEN_W / 6f, 0f, 0.0016f, 0.0008f, SCREEN_H, 0.0004f, thirdsMat)
            bar(screen, "Third H", 0f, side * SCREEN_H / 6f, 0.0016f, SCREEN_W, 0.0008f, 0.0004f, thirdsMat)
        }

        // Four right-angle focus brackets inset from corners + subtle center crosshair
        val inset = 0.036f
        val arm = 0.044f
        val armT = 0.0032f
        val cx = SCREEN_W * 0.5f - inset
        val cy = SCREEN_H * 0.5f - inset
        for (sx in listOf(-1f, 1f)) {
            for (sy in listOf(-1f, 1f)) {
                bar(screen, "Focus bracket H", sx * (cx - arm * 0.5f), sy * cy, 0.0022f, arm, armT, 0.0006f, cornerMat)
                bar(screen, "Focus bracket V", sx * cx, sy * (cy - arm * 0.5f), 0.0022f, armT, arm, 0.0006f, cornerMat)
            }
        }
        bar(screen, "Center cross H", 0f, 0f, 0.0022f, 0.022f, 0.0018f, 0.0005f, cornerMat)
        bar(screen, "Center cross V", 0f, 0f, 0.0022f, 0.0018f, 0.022f, 0.0005f, cornerMat)

        // Toggleable 2.39:1 anamorphic widescreen matte bars + inner framelines
        val scope = child(screen, "Scope mask", Vector3(0f, 0f, 0.0025f))
        val barH = scopeBarHeight(SCREEN_W, SCREEN_H, 2.39f)
        for (sy in listOf(-1f, 1f)) {
            bar(scope, "Scope matte", 0f, sy * (SCREEN_H * 0.5f - barH * 0.5f), 0f, SCREEN_W, barH, 0.0005f, scopeMaskMat)
            bar(scope, "Scope line", 0f, sy * (SCREEN_H * 0.5f - barH), 0.0003f, SCREEN_W, 0.0015f, 0.0005f, scopeLineMat)
        }
        scope.enabled = false
        scopeGroup = scope

        // Shutter flash overlay
        val flash = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setBaseColor(Color4(1f, 1f, 1f, 0f))
        }
        val fPlane = child(screen, "Shutter flash", Vector3(0f, 0f, .0032f)).apply {
            components.get<TransformComponent>()!!.setScaleVector(Vector3(0f))
            components.set(ModelComponent(screenMesh, flash))
        }
        flashMat = flash
        flashPlane = fPlane
        lens(24)
    }

    fun outline(visible: Boolean, mm: Int, scope: Boolean) {
        val rig = outlineRig ?: return
        outlineWanted = visible
        if (!visible) {
            if (rig.selfEnabled) rig.enabled = false
            return
        }
        if (outlineSpec == (mm to scope)) return
        outlineSpec = mm to scope
        val bounds = finderBounds(mm, scope, 1.5f)
        val length = bounds.halfWidth * .11f
        for ((index, tick) in ticks.withIndex()) {
            val sx = if (index and 2 == 0) -1 else 1
            val sy = if (index and 4 == 0) -1 else 1
            val w = if (index % 2 == 0) length else .0032f
            val h = if (index % 2 == 0) .0032f else length
            tick.components.get<TransformComponent>()!!.apply {
                setPosition(Vector3(sx * (bounds.halfWidth - w/2), sy * (bounds.halfHeight - h/2), -bounds.depth))
                setScaleVector(Vector3(w, h, .001f))
            }
        }
    }

    fun trackOutline(head: TrackedDevice?) {
        val rig = outlineRig ?: return
        if (!outlineWanted || head == null) {
            if (rig.selfEnabled) rig.enabled = false
            return
        }
        rig.components.get<TransformComponent>()!!.apply {
            setPosition(head.position)
            setQuaternion(head.rotation)
        }
        if (!rig.selfEnabled) rig.enabled = true
    }

    fun setVisible(visible: Boolean) {
        if (cadence.visible == visible) return
        cadence.show(visible)
        screenGroup?.enabled = visible
    }

    fun invalidate() = cadence.invalidate()

    fun captureIfNeeded(nowNanos: Long) {
        if (!cadence.takeCapture(nowNanos)) return
        try {
            observer.captureSceneOnce()
        } catch (error: RuntimeException) {
            if (!msaaEnabled) throw error
            Log.w("LensStageViewfinder", "MSAA capture failed, retrying single-sample capture", error)
            disableMsaa()
            invalidate()
        }
    }

    private fun disableMsaa() {
        runCatching { camera.antiAliasingMode = AntiAliasingMode.OFF }
            .onFailure { Log.w("LensStageViewfinder", "Unable to reset capture antialiasing", it) }
        msaaEnabled = false
    }

    fun setAspectScope(scope: Boolean) {
        if (scopeState == scope) return
        scopeState = scope
        scopeGroup?.enabled = scope
        invalidate()
    }

    fun setFlash(alpha: Float) {
        val a = alpha.coerceIn(0f, 1f)
        val plane = flashPlane ?: return
        val mat = flashMat ?: return
        if (a <= 0.01f) {
            plane.components.get<TransformComponent>()?.setScaleVector(Vector3(0f))
        } else {
            plane.components.get<TransformComponent>()?.setScaleVector(Vector3(1f))
            mat.setBaseColor(Color4(1f, 1f, 1f, a))
        }
    }

    fun pose(pose: Camera) {
        if (!viewfinderPoseChanged(lastPose, pose)) return
        cameraYaw.components.get<TransformComponent>()!!.apply {
            setPosition(Vector3(pose.position.x, pose.position.y, pose.position.z))
            setEulerAngles(EulerAngles(0f, pose.yaw, 0f))
        }
        observer.components.get<TransformComponent>()!!.setQuaternion(opticalPitchRoll(pose.pitch, pose.roll))
        lastPose = pose
        invalidate()
    }

    fun mount(pose: FramingPose) {
        if (pose == lastMount) return
        val transform = screenGroup?.components?.get<TransformComponent>() ?: return
        val rotation = EulerAngles(0f, pose.yaw, 0f).toQuat() * opticalPitchRoll(pose.pitch, pose.roll)
        transform.setPosition(Vector3(pose.position.x, pose.position.y, pose.position.z))
        transform.setQuaternion(rotation)
        transform.setScaleVector(Vector3(1f))
        lastMount = pose
    }

    fun lens(mm: Int) {
        if (mm == focal) return
        camera.setPerspectiveCameraParameters(verticalFov(mm), 16f / 9f, CAMERA_NEAR, CAMERA_FAR)
        focal = mm
        invalidate()
    }

    private fun child(parent: Entity, name: String, position: Vector3) = Entity().also {
        parent.addChild(it)
        it.setName(name)
        it.components.get<TransformComponent>()!!.setPosition(position)
    }

    private fun <T : Resource> own(resource: T) = resource.also { resources.add(it); it.toGlobal() }

    override fun close() {
        if (::cameraYaw.isInitialized && cameraYaw.valid) cameraYaw.destroy()
        if (root.valid) root.destroy()
        resources.asReversed().forEach { if (it.valid) it.close() }
    }
}
