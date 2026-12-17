package com.lensstage.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.Log
import com.lensstage.app.domain.*
import com.lensstage.app.platform.FramingPose
import com.lensstage.app.platform.TrackedDevice
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SetState
import com.lensstage.app.state.Space
import com.pico.spatial.core.coordinate.SpatialCoordinateSpaceConverter
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.light.ShadowClippingPlaneType
import com.pico.spatial.core.ecs.particle.*
import com.pico.spatial.core.math.Int3
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.gesture.data.InputDevicePose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.tan

private const val TABLE_LAMP_GUIDE_LENGTH = 2.95f

private val Entity.pose get() = checkNotNull(components.get<TransformComponent>())
private fun V3.vector() = Vector3(x, y, z)
private fun Vector3.point() = V3(x, y, z)
private fun V3.angles() = EulerAngles(x, y, z)

/** Each container owns its ECS resources; stageSet is isolated from stageGuides for Viewfinder capture. */
internal class FilmSetRenderer(
    private val studio: Boolean,
    private val inputCoordinates: SpatialCoordinateSpaceConverter,
) : AutoCloseable {
    companion object {
        // Both containers run on the spatial UI thread in the same process.
        private var liveTable: FilmSetRenderer? = null

        fun captureLiveTable() {
            if (LensStageStore.state.value.space == Space.TABLE) {
                liveTable?.captureTable()
            }
        }

        fun stopLiveTablePip() {
            LensStageStore.hideMrPip()
            liveTable?.finder?.setVisible(false)
        }
    }

    val root = Entity()
    private val viewYaw = Entity().also { root.addChild(it) }
    private val world = Entity().also { viewYaw.addChild(it) }

    // Strict separation: stageSet goes into Viewfinder INCLUDE_RENDER_LIST_ONLY; stageGuides is director-only.
    private val stageSet = Entity().also { it.setName("LensStage stageSet"); world.addChild(it) }
    private val stageGuides = Entity().also { it.setName("LensStage stageGuides"); world.addChild(it) }
    private val stageBeams = Entity().also { it.setName("LensStage atmosphere beams"); world.addChild(it) }

    private val resources = mutableListOf<Resource>()
    private val meshes = mutableMapOf<Solid, MeshResource>()
    private val materials = mutableMapOf<Pair<Int, SurfaceFinish>, PhysicallyBasedMaterial>()
    private val plasterMaterials = mutableMapOf<Pair<Int, SurfaceFinish>, PhysicallyBasedMaterial>()
    private val plasterRamp by lazy {
        own(createTexture(PlasterRelief.ramp(), PlasterRelief.WIDTH, 1, "lensstage_plaster_wash", linear = true))
    }
    private val unlitMaterials = mutableMapOf<Int, UnlitMaterial>()
    private var beamTexture: TextureResource? = null
    private val studioBeam by lazy { makeStudioBeam() }
    private val objects = mutableMapOf<Int, Entity>()
    private val propModels = mutableMapOf<Int, Model>()
    private val propMeshes = mutableMapOf<Int, MutableList<MeshResource>>()
    private val buildNodes = mutableMapOf<Int, List<BuildNode>>()
    private var renderedConstruction: BuildPlayback? = null
    private var renderedAdjustment: SceneAdjustment? = null
    private var adjustmentProgress = 0f
    private val lights = mutableMapOf<Int, SpotLightComponent>()
    private val lampGuides = mutableMapOf<Int, LampGuide>()
    private var studioEye: Vector3? = null

    private val skyTextures = mutableMapOf<Style, TextureResource>()
    private val environmentMaps = mutableMapOf<Style, TextureResource?>()
    private var environmentLighting: StageEnvironmentLightingComponent? = null
    private var atmosphereRoot: Entity? = null
    private var extendedGround: Entity? = null
    private var extendedGroundMesh: MeshResource? = null
    private var haze: UnlitMaterial? = null
    private var atmosphereParticles: Entity? = null
    private val particleTextures = mutableMapOf<Boolean, TextureResource>()
    private val deckMaterials = mutableMapOf<Style, PhysicallyBasedMaterial>()
    private val stylePreparation = Mutex()
    private lateinit var deckTop: Entity
    private lateinit var deckTopMesh: MeshResource
    private lateinit var fillEntity: Entity
    private lateinit var fillLight: DirectionalLightComponent
    private var appliedDeckStyle: Style? = null
    private var skyDome: Entity? = null
    private var skyMaterial: UnlitMaterial? = null
    private var appliedSkyStyle: Style? = null
    private var appliedSkyFade: Float = -1f

    private var selectionRoot: Entity? = null
    private var selectionRing: Entity? = null
    private var selectionDropLine: Entity? = null
    private var selectionCenterDot: Entity? = null
    private val selectionEdges = mutableListOf<Entity>()

    private var miniCamRoot: Entity? = null
    private var miniCamStem: Entity? = null
    private var frustumRays: List<Pair<Pair<Float, Float>, Entity>> = emptyList()
    private var frustumEdges: List<Pair<Int, Entity>> = emptyList()
    private var appliedFrustumFocal = -1
    private val shotPins = mutableMapOf<String, ShotPin>()
    private val motionPaths = mutableMapOf<String, MotionPath>()
    private val shotPinMaterial by lazy { guideMaterial(Color4(.65f, .83f, .93f, .52f)) }
    private val shotHighlightMaterial by lazy { guideMaterial(Color4(1f, .74f, .35f, .92f)) }
    private val motionPathMaterial by lazy { guideMaterial(Color4(.38f, .86f, 1f, .34f)) }
    private var actionAxisStrip: Entity? = null

    private var previous: SetState? = null
    private var lastScale = -1f
    private lateinit var deckNode: Entity
    private lateinit var openingMarks: Entity
    private lateinit var floorGrid: Entity
    private val gridX = mutableMapOf<Int, Entity>()
    private val gridZ = mutableMapOf<Int, Entity>()
    private val borderNodes = mutableListOf<Entity>()
    private var visibleDeck: SetSurface? = null
    private var lastTravelFrame: StageTransitionFrame? = null
    private var framedStudioOrigin: StageOrigin? = null
    private var travelProgress = 0f
    private var handoffAnchor: TableAnchor? = null
    private var hudVisible = false
    private var finder: Viewfinder? = null

    private class BuildNode(val entity: Entity, val pivotY: Float, val tier: Int) {
        var growth = BuildGrowth(1f, 1f, true)
    }

    private data class LampGuide(
        val root: Entity,
        val discMat: UnlitMaterial,
        val beamRoot: Entity,
        val beamEntity: Entity,
        val beamMat: UnlitMaterial,
        var beamLength: Float = 0f,
        var beamColor: Color4 = Color4.WHITE,
        var facing: StudioBeam.Facing? = null,
    )

    private data class ShotPin(val root: Entity, val highlight: Entity)
    private data class MotionPath(
        val root: Entity, val segments: List<Entity>, val samples: List<MotionSample>, var highlighted: Boolean,
    )

    fun attachMonitor(entity: Entity) {
        val state = LensStageStore.state.value
        finder = Viewfinder(entity, stageSet).also {
            it.initialize()
            it.pose(state.camera)
            it.lens(state.focal)
            it.setAspectScope(state.aspectScope)
        }
    }

    fun deviceInStudio(device: TrackedDevice): FramingPose {
        // The monitor and attachments are siblings of the raised set root, in container meters.
        val rotation = device.rotation.toEulerAngles()
        return FramingPose(device.position.point(), rotation.yaw, rotation.pitch, rotation.roll)
    }

    fun cameraInSet(device: TrackedDevice): Camera {
        val position = world.convertPositionFrom(device.position, null)
        val rotation = world.convertRotationFrom(device.rotation, null).toEulerAngles()
        return Camera(position.point(), rotation.yaw, rotation.pitch, rotation.roll)
    }

    fun faceStudioBeams(head: TrackedDevice?) {
        val eye = world.convertPositionFrom(head?.position ?: Vector3(0f, STAGE_EYE_HEIGHT, 0f), null)
        if (studioEye?.let { (it - eye).length() < .002f } == true) return
        studioEye = eye
        lampGuides.values.forEach { faceBeam(it, eye) }
    }

    fun placeMonitor(pose: FramingPose) {
        finder?.mount(pose)
    }

    fun frameStudioOrigin(state: SetState, origin: StageOrigin?) {
        if (origin == null || origin == framedStudioOrigin) return
        framedStudioOrigin = origin
        applyStageFrame(stageTransitionFrame(1f, handoffAnchor ?: TableAnchor.calibrated(state.miniatureScale),
            origin, state.miniatureDeck))
    }

    fun frameStudioCamera(camera: Camera) {
        finder?.pose(camera)
    }

    fun captureFinder() {
        finder?.captureIfNeeded(android.os.SystemClock.elapsedRealtimeNanos())
    }

    fun placeOutline(head: TrackedDevice?) {
        finder?.trackOutline(head)
    }

    fun setFlash(alpha: Float) {
        finder?.setFlash(alpha)
    }

    fun stageDelta(delta: Vector3): V3 {
        // Subtraction removes the window origin; inverse scale and tabletop tilt both apply.
        val base = if (studio) null else root
        val local = world.convertPositionFrom(delta, base) - world.convertPositionFrom(Vector3(0f), base)
        return V3(local.x, local.y, local.z)
    }

    fun stageDragRay(pose: InputDevicePose): StageDragRay? {
        if (pose == InputDevicePose.identity() || lastScale <= 0f) return null
        return runCatching {
            val raw = pose.rawPosition
            val origin = inputCoordinates.convertPosition(
                Vector3(raw.x, raw.y, raw.z), ViewCoordinateSpace.Global, world
            )
            val rotation = inputCoordinates.convertRotation(
                pose.rawRotation.toQuaternion(), ViewCoordinateSpace.Global, world
            )
            // Full-size sets can be grabbed across the deck; use physical reach on the miniature.
            StageDragRay(origin.point(), rotation.rotateVector(Vector3.BACK).point(),
                maxDistance = if (studio) 18f else 8f / lastScale)
        }.getOrNull()
    }

    private fun tablePose(destination: Entity? = null): TableAnchor? = runCatching {
        val localPosition = world.convertPositionTo(Vector3(0f), destination)
        val localRotation = world.convertRotationTo(Quat.identity(), destination)
        val localScale = world.convertScaleTo(Vector3(1f), destination)
        // With a null target PICO reports the current container, not a shared origin.
        // Cross into the Stage first so the handoff includes window placement and orientation.
        val position = destination?.convertPositionTo(localPosition, null) ?: localPosition
        val rotation = (destination?.convertRotationTo(localRotation, null) ?: localRotation).toEulerAngles()
        val scale = destination?.convertScaleTo(localScale, null) ?: localScale
        TableAnchor(position.point(), V3(rotation.pitch, rotation.yaw, rotation.roll), scale.x)
            .takeIf { it.valid && scale.y.isFinite() && scale.z.isFinite() && scale.y > 0f && scale.z > 0f }
    }.getOrNull()

    private fun captureTable() {
        val local = tablePose()
        val snapshot = LensStageStore.state.value
        val fallback = TableAnchor.calibrated(snapshot.miniatureScale)
        LensStageStore.rememberTableAnchor(local?.let {
            it.copy(position = fallback.position + it.position + V3(0f, .22f, -snapshot.tableView.depth))
        } ?: fallback)
    }

    fun alignToTable(state: SetState) {
        val live = liveTable?.tablePose(root)
        val anchor = live ?: LensStageStore.tableAnchor ?: TableAnchor.calibrated(state.miniatureScale)
        handoffAnchor = anchor
        LensStageStore.rememberTableAnchor(anchor)
        showTravelFrame(state, 0f)
        root.enabled = true
        Log.i("LensStageTravel", "Table anchor=$anchor crossContainer=${live != null}")
    }

    fun showHud(visible: Boolean, state: SetState) {
        if (!studio) return
        hudVisible = visible
        finder?.setVisible(visible && state.monitorVisible)
        finder?.outline(visible && state.displayedFinder == FinderMode.IMMERSIVE, state.focal, state.aspectScope)
    }

    fun showTravelFrame(state: SetState, progress: Float) {
        travelProgress = progress
        val frame = stageTransitionFrame(progress,
            handoffAnchor ?: TableAnchor.calibrated(state.miniatureScale), state.stageOrigin ?: StageOrigin.at(state.camera),
            state.miniatureDeck)
        applyStageFrame(frame)
        if (lastScale != frame.scale) {
            if (previous?.props === state.props) refreshLightScale(state, frame.scale)
            syncConstruction(state, frame.scale)
            applySceneAdjustment(state, frame.scale)
            lastScale = frame.scale
        }
    }

    private fun applyStageFrame(frame: StageTransitionFrame) {
        val old = lastTravelFrame
        if (frame == old) return
        lastTravelFrame = frame
        if (old?.yaw != frame.yaw) viewYaw.pose.setEulerAngles(EulerAngles(0f, frame.yaw, 0f))
        if (old?.worldPosition != frame.worldPosition) world.pose.setPosition(frame.worldPosition.vector())
        if (old?.worldRotation != frame.worldRotation) world.pose.setEulerAngles(frame.worldRotation.angles())
        if (old?.scale != frame.scale) world.pose.setScaleVector(Vector3(frame.scale))
        syncDeck(frame.deck)
        setSkyFade(frame.skyAlpha)
        if (old?.skyAlpha == frame.skyAlpha && old.deck == frame.deck) return
        val miniatureGuide = 1f - (frame.skyAlpha * 5f).coerceAtMost(1f)
        miniCamRoot?.let {
            it.enabled = miniatureGuide > 0f
            it.pose.setScaleVector(Vector3(miniatureGuide.coerceAtLeast(.01f)))
        }
        miniCamStem?.enabled = miniatureGuide > .6f
        val expanded = frame.skyAlpha >= .65f
        atmosphereRoot?.enabled = expanded
        deckTop.enabled = !expanded
        deckNode.enabled = !expanded
        floorGrid.enabled = !expanded && previous?.hasScene == true
        borderNodes.forEach { it.enabled = !expanded }
    }

    fun initialize(state: SetState) {
        root.setName(if (studio) "LensStage studio" else "LensStage miniature")
        deckNode = box(stageSet, studioDeck.center, studioDeck.size, studioDeck.shade)
        if (studio) {
            // Await the Stage container pose before exposing any duplicate miniature.
            root.enabled = false
            root.pose.setPosition(Vector3(0f, STAGE_EYE_HEIGHT, 0f))
        } else {
            world.pose.setPosition(Vector3(0f, state.tableSurfaceY, state.tableView.depth))
            world.pose.setEulerAngles(EulerAngles(state.tableTilt, -9f, 0f))
        }
        deckTop = Entity().also { stageSet.addChild(it); it.setName("LensStage finished deck") }
        deckTopMesh = own(MeshResource.createWithMeshModel(
            MeshModel(
                listOf(Vector3(-.5f, 0f, -.5f), Vector3(-.5f, 0f, .5f), Vector3(.5f, 0f, .5f), Vector3(.5f, 0f, -.5f)),
                listOf(0, 1, 2, 0, 2, 3), List(4) { Vector3(0f, 1f, 0f) },
                uv0 = listOf(Vector2(0f, 0f), Vector2(0f, 3f), Vector2(3.5f, 3f), Vector2(3.5f, 0f))
            ), BoundingBox(Vector3(0f), Vector3(.5f, .001f, .5f)), "lensstage_deck_top"
        ))
        deckTop.components.set(DynamicShadowComponent(false, true))
        val fill = Entity().also { fillEntity = it }
        stageSet.addChild(fill)
        fillLight = DirectionalLightComponent(Color4.WHITE, 550f, false)
        fill.components.set(fillLight)

        if (studio) {
            val skyDome = Entity()
            skyDome.setName("LensStage skydome")
            stageSet.addChild(skyDome)
            val skyMesh = panoramicDome(57f)
            val skyMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
                setDepthWrite(false)
                setCullingMode(MaterialCullingMode.NONE)
                setApplyToneMapping(false)
                setBaseColor(Color4(1f, 1f, 1f, 0f))
            }
            skyDome.enabled = false
            skyDome.components.set(ModelComponent(skyMesh, skyMat))
            this.skyDome = skyDome
            skyMaterial = skyMat
            initializeAtmosphere()
        }

        buildFloorGuides()
        buildSelectionGuide()
        buildMiniCamera(state)
        if (!studio) liveTable = this
        sync(state)
        Log.i("LensStage", "Ready ${if (studio) "studio" else "table"} with ${objects.size} props")
    }

    private fun buildFloorGuides() {
        val unitBox = mesh(Solid.BOX)
        val gridMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4(0.68f, 0.70f, 0.74f, 0.24f))
        }
        val axisMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4(0.86f, 0.88f, 0.92f, 0.42f))
        }
        val borderMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4(0.92f, 0.94f, 0.96f, 0.62f))
        }

        fun strip(pos: Vector3, scale: Vector3, mat: UnlitMaterial, parent: Entity = stageGuides): Entity {
            val e = Entity()
            parent.addChild(e)
            e.pose.setPosition(pos)
            e.pose.setScaleVector(scale)
            e.components.set(ModelComponent(unitBox, mat))
            return e
        }

        floorGrid = Entity().also { stageGuides.addChild(it) }
        for (x in -7..7) gridX[x] = strip(Vector3(0f), Vector3(1f), if (x == 0) axisMat else gridMat, floorGrid)
        for (z in -7..6) gridZ[z] = strip(Vector3(0f), Vector3(1f), if (z == 0) axisMat else gridMat, floorGrid)
        repeat(4) { borderNodes += strip(Vector3(0f), Vector3(1f), borderMat) }
        openingMarks = Entity().also { stageGuides.addChild(it) }

        // Classic cinema T-marks (crimson for key actor, amber for secondary blocking)
        val crimsonTape = own(UnlitMaterial.create()).apply {
            setApplyToneMapping(false)
            setBaseColor(Color4(0.82f, 0.24f, 0.22f, 1f))
        }
        val amberTape = own(UnlitMaterial.create()).apply {
            setApplyToneMapping(false)
            setBaseColor(Color4(0.90f, 0.64f, 0.20f, 1f))
        }
        fun tMark(x: Float, z: Float, yaw: Float, mat: UnlitMaterial) {
            val anchor = Entity()
            openingMarks.addChild(anchor)
            anchor.pose.setPosition(Vector3(x, 0.0045f, z))
            anchor.pose.setEulerAngles(EulerAngles(0f, yaw, 0f))
            strip(Vector3(0f, 0f, 0f), Vector3(0.28f, 0.0016f, 0.030f), mat, parent = anchor)
            strip(Vector3(0f, 0f, 0.095f), Vector3(0.030f, 0.0016f, 0.19f), mat, parent = anchor)
        }
        tMark(-0.60f, 0.02f, 34f, crimsonTape)
        tMark(0.66f, 0.38f, -44f, amberTape)
        tMark(0.00f, 1.15f, 0f, amberTape)
    }

    private var deskContact: Entity? = null
    private fun syncDeskContact(state: SetState) {
        if (state.tableAlignment == null) {
            deskContact?.enabled = false
            return
        }
        val shadow = deskContact ?: Entity().also { base ->
            stageGuides.addChild(base)
            base.pose.setEulerAngles(EulerAngles(-90f, 0f, 0f))
            val size = 64
            val mask = IntArray(size * size) { i ->
                val distance = maxOf(abs(i % size - 31.5f), abs(i / size - 31.5f))
                (84f * ((31.5f - distance) / 4f).coerceIn(0f, 1f)).toInt() shl 24
            }
            val tex = texture(mask, size, size, "table contact")
            val mat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
                setDepthWrite(false)
                setApplyToneMapping(false)
                setBaseColor(Color4.WHITE)
                setBaseColorTextureParameter(MaterialTextureParameter(tex, trilinearSampler()))
            }
            base.components.set(ModelComponent(contactMesh, mat))
            deskContact = base
        }
        val deck = state.miniatureDeck
        shadow.enabled = true
        shadow.pose.setPosition(Vector3(deck.center.x, deck.center.y - deck.size.y * .5f, deck.center.z))
        shadow.pose.setScaleVector(Vector3(deck.size.x * 1.10f, deck.size.z * 1.10f, 1f))
    }

    private fun syncDeck(deck: SetSurface) {
        if (visibleDeck == deck) return
        visibleDeck = deck
        deckNode.pose.setPosition(deck.center.vector())
        deckNode.pose.setScaleVector(deck.size.vector())
        deckTop.pose.setPosition(Vector3(deck.center.x, .0008f, deck.center.z))
        deckTop.pose.setScaleVector(Vector3(deck.size.x, 1f, deck.size.z))
        val left = deck.center.x - deck.size.x / 2f
        val right = deck.center.x + deck.size.x / 2f
        val back = deck.center.z - deck.size.z / 2f
        val front = deck.center.z + deck.size.z / 2f
        for ((x, line) in gridX) {
            line.enabled = x > left + .02f && x < right - .02f
            line.pose.setPosition(Vector3(x.toFloat(), .003f, deck.center.z))
            line.pose.setScaleVector(Vector3(.012f, .001f, deck.size.z - .03f))
        }
        for ((z, line) in gridZ) {
            line.enabled = z > back + .02f && z < front - .02f
            line.pose.setPosition(Vector3(deck.center.x, .003f, z.toFloat()))
            line.pose.setScaleVector(Vector3(deck.size.x - .03f, .001f, .012f))
        }
        for ((i, z) in listOf(back + .01f, front - .01f).withIndex()) {
            borderNodes[i].pose.setPosition(Vector3(deck.center.x, .004f, z))
            borderNodes[i].pose.setScaleVector(Vector3(deck.size.x, .0014f, .018f))
        }
        for ((i, x) in listOf(left + .01f, right - .01f).withIndex()) {
            borderNodes[i + 2].pose.setPosition(Vector3(x, .004f, deck.center.z))
            borderNodes[i + 2].pose.setScaleVector(Vector3(.018f, .0014f, deck.size.z))
        }
    }

    private fun buildSelectionGuide() {
        val rootEntity = Entity()
        stageGuides.addChild(rootEntity)

        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val tex = try {
            val canvas = Canvas(bmp)
            val c = size / 2f
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    c, c, c * 0.96f,
                    intArrayOf(0x00FFFFFF, 0x22FFFFFF, 0x64FFFFFF, 0x00FFFFFF),
                    floatArrayOf(0.55f, 0.72f, 0.86f, 1.0f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawCircle(c, c, c * 0.96f, glowPaint)

            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 18f
                color = 0xFFE8E8EE.toInt()
            }
            canvas.drawCircle(c, c, c * 0.78f, ringPaint)

            val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 6f
                color = 0xFFFFFFFF.toInt()
            }
            canvas.drawCircle(c, c, c * 0.78f, innerRingPaint)

            val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 12f
                color = 0xFFFFFFFF.toInt()
            }
            canvas.drawLine(c, c * 0.06f, c, c * 0.24f, tickPaint)
            canvas.drawLine(c, size - c * 0.06f, c, size - c * 0.24f, tickPaint)
            canvas.drawLine(c * 0.06f, c, c * 0.24f, c, tickPaint)
            canvas.drawLine(size - c * 0.06f, c, size - c * 0.24f, c, tickPaint)

            own(TextureResource.create(bmp, mipmappedTexture("lensstage_selection_ring")))
        } finally {
            bmp.recycle()
        }

        val ringMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setCullingMode(MaterialCullingMode.NONE)
            setApplyToneMapping(false)
            setBaseColor(Color4(1f, 1f, 1f, 1f))
            setBaseColorTextureParameter(MaterialTextureParameter(tex, trilinearSampler()))
        }
        val ringMesh = own(MeshResource.createPlane(1f, 1f))
        val ring = Entity()
        rootEntity.addChild(ring)
        ring.pose.setPosition(Vector3(0f, 0.012f, 0f))
        ring.pose.setEulerAngles(EulerAngles(-90f, 0f, 0f))
        ring.components.set(ModelComponent(ringMesh, ringMat))

        val lineMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4(0.92f, 0.92f, 0.95f, 0.68f))
        }
        val dropLine = Entity()
        rootEntity.addChild(dropLine)
        dropLine.components.set(ModelComponent(mesh(Solid.BOX), lineMat))

        val dot = Entity()
        rootEntity.addChild(dot)
        dot.pose.setPosition(Vector3(0f, 0.009f, 0f))
        dot.pose.setScaleVector(Vector3(0.09f, 0.003f, 0.09f))
        dot.components.set(ModelComponent(mesh(Solid.CYLINDER), lineMat))

        selectionRoot = rootEntity
        selectionRing = ring
        selectionDropLine = dropLine
        selectionCenterDot = dot
        if (!studio) repeat(12) {
            selectionEdges += guideBox(rootEntity, V3(), V3(.01f,.01f,.01f), shotHighlightMaterial)
        }
    }

    private fun buildMiniCamera(state: SetState) {
        val camRoot = Entity()
        stageGuides.addChild(camRoot)

        val unitBox = mesh(Solid.BOX)
        val unitCyl = mesh(Solid.CYLINDER)
        val bodyMat = material(0.92f)
        val lensMat = material(0.18f)
        val tallyMat = own(UnlitMaterial.create()).apply {
            setApplyToneMapping(false)
            setBaseColor(Color4(0.92f, 0.22f, 0.24f, 1f))
        }
        val frustumMat = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4(0.68f, 0.94f, 0.84f, 0.82f))
        }

        fun part(meshRes: MeshResource, mat: Material, pos: Vector3, scale: Vector3, rot: EulerAngles = EulerAngles(0f, 0f, 0f)): Entity {
            val e = Entity()
            camRoot.addChild(e)
            e.pose.setPosition(pos)
            e.pose.setScaleVector(scale)
            e.pose.setEulerAngles(rot)
            e.components.set(ModelComponent(meshRes, mat))
            return e
        }

        // Porcelain cinema camera silhouette aiming along -Z
        part(unitBox, bodyMat, Vector3(0f, 0f, 0.16f), Vector3(0.30f, 0.26f, 0.40f)).also {
            if (!studio) makeGuideInteractive(it, "cam-mini")
        }
        part(unitCyl, lensMat, Vector3(0f, 0f, -0.09f), Vector3(0.16f, 0.18f, 0.16f), EulerAngles(90f, 0f, 0f))
        part(unitBox, lensMat, Vector3(0f, 0f, -0.19f), Vector3(0.26f, 0.18f, 0.08f))
        part(unitCyl, bodyMat, Vector3(0f, 0.22f, 0.08f), Vector3(0.20f, 0.08f, 0.20f), EulerAngles(0f, 0f, 90f))
        part(unitCyl, bodyMat, Vector3(0f, 0.22f, 0.26f), Vector3(0.20f, 0.08f, 0.20f), EulerAngles(0f, 0f, 90f))
        part(unitBox, tallyMat, Vector3(0f, 0.15f, -0.02f), Vector3(0.055f, 0.055f, 0.055f))

        val rays = listOf(-1f to 1f, 1f to 1f, -1f to -1f, 1f to -1f).map { sign ->
            sign to Entity().also {
                camRoot.addChild(it)
                it.components.set(ModelComponent(unitBox, frustumMat))
            }
        }
        val edges = (0..3).map { idx ->
            idx to Entity().also {
                camRoot.addChild(it)
                it.components.set(ModelComponent(unitBox, frustumMat))
            }
        }
        val stem = Entity()
        stageGuides.addChild(stem)
        stem.components.set(ModelComponent(unitBox, frustumMat))

        miniCamRoot = camRoot
        miniCamStem = stem
        frustumRays = rays
        frustumEdges = edges
        appliedFrustumFocal = -1
        syncMiniCamera(state)
    }

    private fun syncMiniCamera(state: SetState) {
        val camRoot = miniCamRoot ?: return
        val cam = state.camera
        val pos = mrTableCameraPosition(cam.position)
        camRoot.pose.setPosition(pos.vector())
        camRoot.pose.setQuaternion(EulerAngles(0f, cam.yaw, 0f).toQuat() * opticalPitchRoll(cam.pitch, cam.roll))

        miniCamStem?.let { stem ->
            val h = pos.y.coerceAtLeast(0.01f)
            stem.pose.setPosition(Vector3(pos.x, h * 0.5f, pos.z))
            stem.pose.setScaleVector(Vector3(0.020f, h, 0.020f))
        }

        if (appliedFrustumFocal != state.focal) {
            val f = cameraFrustum(state.focal, depth = 1.25f)
            for ((sign, entity) in frustumRays) {
                val dx = sign.first * f.halfWidth
                val dy = sign.second * f.halfHeight
                val dz = -f.depth
                val orient = frustumRayOrientation(dx, dy, dz)
                entity.pose.setPosition(Vector3(dx * 0.5f, dy * 0.5f, dz * 0.5f))
                entity.pose.setEulerAngles(EulerAngles(orient.pitchDeg, orient.yawDeg, 0f))
                entity.pose.setScaleVector(Vector3(0.020f, 0.020f, orient.length))
            }
            for ((idx, entity) in frustumEdges) {
                when (idx) {
                    0 -> {
                        entity.pose.setPosition(Vector3(0f, f.halfHeight, -f.depth))
                        entity.pose.setScaleVector(Vector3(f.halfWidth * 2f, 0.020f, 0.020f))
                    }
                    1 -> {
                        entity.pose.setPosition(Vector3(0f, -f.halfHeight, -f.depth))
                        entity.pose.setScaleVector(Vector3(f.halfWidth * 2f, 0.020f, 0.020f))
                    }
                    2 -> {
                        entity.pose.setPosition(Vector3(-f.halfWidth, 0f, -f.depth))
                        entity.pose.setScaleVector(Vector3(0.020f, f.halfHeight * 2f, 0.020f))
                    }
                    else -> {
                        entity.pose.setPosition(Vector3(f.halfWidth, 0f, -f.depth))
                        entity.pose.setScaleVector(Vector3(0.020f, f.halfHeight * 2f, 0.020f))
                    }
                }
            }
            appliedFrustumFocal = state.focal
        }
    }

    private fun syncSelectionGuide(state: SetState) {
        val rootEntity = selectionRoot ?: return
        val prop = state.subject
        rootEntity.enabled = prop != null
        if (prop == null) return
        rootEntity.pose.setPosition(Vector3(prop.position.x, 0f, prop.position.z))
        val ringDiameter = when (val model = prop.model) {
            is Model.Stock -> when (model.asset.family) {
                Family.SET -> (1.55f * prop.scale).coerceIn(0.65f, 2.6f)
                Family.ACTOR -> (0.88f * prop.scale).coerceIn(0.45f, 1.8f)
                Family.LIGHT -> 0.78f
            }
            is Model.Blueprint, is Model.CodeMesh -> (1.45f * prop.scale).coerceIn(0.65f, 2.6f)
        }
        selectionRing?.pose?.setScaleVector(Vector3(ringDiameter, ringDiameter, 1f))
        val elevated = prop.position.y > 0.15f
        selectionDropLine?.let { line ->
            line.enabled = elevated
            if (elevated) {
                val h = prop.position.y
                line.pose.setPosition(Vector3(0f, h * 0.5f, 0f))
                line.pose.setScaleVector(Vector3(0.016f, h, 0.016f))
            }
        }
        selectionCenterDot?.enabled = elevated
        if (!studio && selectionEdges.isNotEmpty()) {
            val box = propBounds(prop)
            val center = box.center + V3(-prop.position.x, 0f, -prop.position.z)
            val extent = (box.max + box.min * -1f) * .5f + V3(.025f,.025f,.025f)
            val width = (.0014f / state.miniatureScale).coerceIn(.008f,.035f)
            var index = 0
            fun edge(offset: V3, size: V3) {
                selectionEdges[index++].pose.apply {
                    setPosition((center + offset).vector())
                    setScaleVector(size.vector())
                }
            }
            for (a in listOf(-1f, 1f)) for (b in listOf(-1f, 1f)) {
                edge(V3(0f, a*extent.y, b*extent.z), V3(2*extent.x, width, width))
                edge(V3(a*extent.x, 0f, b*extent.z), V3(width, 2*extent.y, width))
                edge(V3(a*extent.x, b*extent.y, 0f), V3(width, width, 2*extent.z))
            }
        }
    }

    private fun panoramicDome(radius: Float): MeshResource {
        // The bitmap starts at the zenith; SPR samples the bitmap from the bottom at V = 0.
        val rings = SKY_RINGS
        val meridians = SKY_MERIDIANS
        val vertices = ArrayList<Vector3>((rings + 1) * (meridians + 1))
        val uv = ArrayList<Vector2>((rings + 1) * (meridians + 1))
        val indices = ArrayList<Int>(rings * meridians * 6)
        for (row in 0..rings) {
            val v = row.toFloat() / rings
            val latitude = (.5 - v) * kotlin.math.PI
            val ringRadius = radius * kotlin.math.cos(latitude).toFloat()
            val y = radius * kotlin.math.sin(latitude).toFloat()
            for (column in 0..meridians) {
                val u = column.toFloat() / meridians
                val longitude = u * (2 * kotlin.math.PI)
                vertices += Vector3(
                    ringRadius * kotlin.math.sin(longitude).toFloat(),
                    y,
                    -ringRadius * kotlin.math.cos(longitude).toFloat()
                )
                uv += Vector2(u, 1f - v)
                if (row == rings || column == meridians) continue
                val i = row * (meridians + 1) + column
                val next = i + meridians + 1
                if (row != 0) indices.addAll(listOf(i, next, i + 1))
                if (row != rings - 1) indices.addAll(listOf(i + 1, next, next + 1))
            }
        }
        return own(MeshResource.createWithMeshModel(
            MeshModel(vertices, indices, uv0 = uv),
            BoundingBox(Vector3(0f), Vector3(radius)), "lensstage_equirectangular_dome"
        ))
    }

    private fun createTexture(pixels: IntArray, width: Int, height: Int, name: String, linear: Boolean = false): TextureResource {
        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        return try {
            TextureResource.create(bmp, mipmappedTexture(name, linear))
        } finally {
            bmp.recycle()
        }
    }

    private fun texture(pixels: IntArray, width: Int, height: Int, name: String) =
        own(createTexture(pixels, width, height, name))

    private suspend fun loadStyleTexture(load: () -> TextureResource): TextureResource {
        var pending: TextureResource? = null
        try {
            withContext(Dispatchers.Default) {
                pending = load()
                pending?.toGlobal()
            }
            return checkNotNull(pending).also { resources.add(it); pending = null }
        } finally {
            pending?.close()
        }
    }

    private fun groundPlane(radius: Float, y: Float, tile: Boolean): MeshResource {
        val points = listOf(Vector3(-radius, y, -radius), Vector3(-radius, y, radius),
            Vector3(radius, y, radius), Vector3(radius, y, -radius))
        val uv = points.map { p ->
            if (tile) Vector2(p.x / 4f + 1.75f, p.z / 4f + 1.6875f)
            else Vector2(.5f + p.x / (2f * radius), .5f + p.z / (2f * radius))
        }
        return own(MeshResource.createWithMeshModel(MeshModel(points, listOf(0, 1, 2, 0, 2, 3),
            List(4) { Vector3(0f, 1f, 0f) }, uv0 = uv),
            BoundingBox(Vector3(0f, y, 0f), Vector3(radius, .01f, radius)), "lensstage_ground_$tile"))
    }

    private fun initializeAtmosphere() {
        val atmosphere = Entity().also {
            it.setName("LensStage atmosphere")
            it.enabled = false
            stageSet.addChild(it)
        }
        atmosphereRoot = atmosphere
        extendedGround = Entity().also {
            atmosphere.addChild(it)
            it.components.set(DynamicShadowComponent(false, true))
        }
        extendedGroundMesh = groundPlane(65f, 0f, tile = true).also {
            extendedGround?.components?.set(ModelComponent(it, material(studioDeck.shade)))
        }
        val size = 128
        val fog = IntArray(size * size) { index ->
            val x = 2f * (index % size + .5f) / size - 1f
            val z = 2f * (index / size + .5f) / size - 1f
            val alpha = (StudioTextures.groundHaze(kotlin.math.hypot(x, z)) * 255f).toInt()
            (alpha shl 24) or 0xFFFFFF
        }
        val fogMap = texture(fog, size, size, "lensstage_ground_haze")
        val material = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColorTextureParameter(MaterialTextureParameter(fogMap, trilinearSampler()))
        }
        haze = material
        Entity().also {
            atmosphere.addChild(it)
            it.components.set(ModelComponent(groundPlane(60f, .013f, tile = false), material))
        }
        // Keep the horizon neutral so a director's mesh can represent any location.
        // Reuse the ground haze's radial falloff vertically, fading into the existing sky.
        Entity().also {
            atmosphere.addChild(it)
            it.components.set(ModelComponent(horizonVeil(), material))
        }
    }

    private fun horizonVeil(): MeshResource {
        val radius = 28f
        val points = ArrayList<Vector3>()
        val uv = ArrayList<Vector2>()
        val indices = ArrayList<Int>()
        for (column in 0 until SKY_MERIDIANS) {
            val angle = 2 * kotlin.math.PI * column / SKY_MERIDIANS
            val x = radius * kotlin.math.sin(angle).toFloat()
            val z = -radius * kotlin.math.cos(angle).toFloat()
            val i = 2 * column
            val next = (i + 2) % (2 * SKY_MERIDIANS)
            points += Vector3(x, -.1f, z)
            points += Vector3(x, 8f, z)
            uv += Vector2(.74f, .5f)
            uv += Vector2(.53f, .5f)
            indices.addAll(listOf(i, next, i + 1, next, next + 1, i + 1))
        }
        return own(MeshResource.createWithMeshModel(
            MeshModel(points, indices, uv0 = uv),
            BoundingBox(Vector3(0f, 4f, 0f), Vector3(radius, 4.2f, radius)), "lensstage_horizon_veil"
        ))
    }

    private fun applyAtmosphere(style: Style) {
        val atmosphere = atmosphereRoot ?: return
        val look = studioAtmosphere(style)
        haze?.setBaseColor(Color4(look.horizon.x, look.horizon.y, look.horizon.z, 1f))
        val environment = environmentMaps[style]
        if (environment != null) {
            val source = ImageBasedLightSource.Single(environment)
            val light = environmentLighting
            if (light == null) {
                environmentLighting = StageEnvironmentLightingComponent(source, look.environmentExposure).also {
                    atmosphere.components.set(it)
                }
            } else {
                light.source = source
                light.intensityExponent = look.environmentExposure
            }
        } else environmentLighting?.source = ImageBasedLightSource.None
        atmosphereParticles?.destroy()
        buildParticles(atmosphere, style, look)
    }

    private fun buildParticles(atmosphere: Entity, style: Style, look: StudioAtmosphere) {
        val rain = style == Style.RAIN
        val particle = Entity().also {
            it.setName("LensStage ${style.folder} air")
            atmosphere.addChild(it)
            it.pose.setPosition(Vector3(0f, if (rain) 5.8f else 1.8f, -.9f))
        }
        atmosphereParticles = particle
        runCatching {
            val map = particleTextures.getOrPut(rain) {
                val size = 48
                val pixels = IntArray(size * size) { index ->
                    val u = 2f * (index % size + .5f) / size - 1f
                    val v = 2f * (index / size + .5f) / size - 1f
                    val spread = if (rain) 210f else 4f
                    val shape = (1f - v * v).coerceAtLeast(0f)
                    val a = (kotlin.math.exp(-u * u * spread - v * v * 3f) * shape * 255f).toInt()
                    (a shl 24) or 0xFFFFFF
                }
                texture(pixels, size, size, if (rain) "rain_streak" else "air_mote")
            }
            particle.components.set(ParticleComponent().apply {
                emitterShape = ParticleEmitterShape(ParticleEmitterShapeType.BOX,
                    Vector3(13f, if (rain) .12f else 3.3f, 17f), ParticleEmissionLocation.VOLUME,
                    Int3(1, 1, 1), ParticleEmissionSpace.LOCAL, look.particleVelocity.vector().normalize(), 1f, 0f)
                val constant = ParticleVaryingPropertyType.CONSTANT
                birthRateFull = ParticleFloatVaryingProperty(constant, look.particlesPerSecond)
                isLoop = true
                isEmitting = true
                mainSimulation.apply {
                    lifetime = ParticleFloatVaryingProperty(constant, look.particleLifetime)
                    startSpeed = ParticleFloatVaryingProperty(constant, look.particleVelocity.vector().length())
                    startSize = ParticleFloatVaryingProperty(constant, look.particleSize)
                    startColor = ParticleColorVaryingProperty(constant,
                        Color4(look.particleTint.x, look.particleTint.y, look.particleTint.z, look.particleOpacity))
                    emitSpreadingAngle = if (rain) 3f else 70f
                    maxParticleCount = 280
                    simulationSpace = ParticleSpace.LOCAL
                    facingMode = ParticleFacingMode.CAMERA_POSITION
                    material.materialType = ParticleMaterialType.DEFAULT_UNLIT
                    material.blendingMode = ParticleBlendingMode.ALPHA
                    material.baseColorMap = map
                }
            })
        }.onFailure { Log.w("LensStageAtmosphere", "Particles unavailable for ${style.folder}", it) }
    }

    suspend fun prepareStyle(style: Style) = stylePreparation.withLock {
        if (style !in deckMaterials) {
            val pixels = studioFloorCache.floor(style).await()
            val size = StudioTextures.FLOOR_SIZE
            val tint = loadStyleTexture { createTexture(pixels.color, size, size, "${style.folder}_deck_albedo") }
            val roughness = loadStyleTexture {
                createTexture(pixels.roughness, size, size, "${style.folder}_deck_roughness", linear = true)
            }
            val sampler = trilinearSampler(SamplerWrapMode.REPEAT, SamplerWrapMode.REPEAT)
            deckMaterials[style] = own(PhysicallyBasedMaterial.create()).apply {
                setBaseColor(Color4.WHITE)
                setRoughness(1f)
                setMetallic(if (style == Style.SUN) 0f else .04f)
                setBaseColorTextureParameter(MaterialTextureParameter(tint, sampler))
                setRoughnessTextureParameter(MaterialTextureParameter(roughness, sampler))
                stabilizeHighlights()
            }
        }
        if (studio && style !in skyTextures) {
            skyTextures[style] = loadStyleTexture {
                try {
                    TextureResource.load("sky/${style.folder}.jpg", LoadType.FROM_ASSETS,
                        mipmappedTexture("${style.folder}_sky"))
                } catch (error: ResourceLoadingException) {
                    Log.w("LensStageAtmosphere", "Panorama unavailable for ${style.folder}", error)
                    createTexture(StudioTextures.sky(style), StudioTextures.SKY_WIDTH, StudioTextures.SKY_HEIGHT,
                        "${style.folder}_sky_fallback")
                }
            }
        }
        if (studio && style !in environmentMaps) {
            environmentMaps[style] = try {
                loadStyleTexture {
                    TextureResource.load("sky/${style.folder}.hdr", LoadType.FROM_ASSETS,
                        ImageBasedLightingGenerationOption().apply {
                            desiredCubemapFaceSize = 64
                            sampleQuality = ImageBasedLightingSampleQuality.FAST
                        })
                }
            } catch (error: ResourceLoadingException) {
                Log.w("LensStageAtmosphere", "Environment light unavailable for ${style.folder}", error)
                null
            }
        }
        if (LensStageStore.state.value.style == style) {
            applyStudioFinish(style)
            prepareSky(style)
        }
    }

    private fun applyStudioFinish(style: Style) {
        if (style == appliedDeckStyle) return
        val mat = deckMaterials[style] ?: return
        deckTop.components.set(ModelComponent(deckTopMesh, mat))
        extendedGroundMesh?.let { extendedGround?.components?.set(ModelComponent(it, mat)) }
        appliedDeckStyle = style
        finder?.invalidate()
    }

    private fun prepareSky(style: Style) {
        val mat = skyMaterial ?: return
        if (appliedSkyStyle != style) {
            val tex = skyTextures[style] ?: return
            if (style !in environmentMaps) return
            val sampler = trilinearSampler(SamplerWrapMode.REPEAT)
            mat.setBaseColorTextureParameter(MaterialTextureParameter(tex, sampler))
            applyAtmosphere(style)
            appliedSkyStyle = style
            finder?.invalidate()
        }
    }

    private fun setSkyFade(fade: Float) {
        val mat = skyMaterial ?: return
        if (appliedSkyFade != fade) {
            val opaque = skyIsOpaque(fade)
            if (opaque != skyIsOpaque(appliedSkyFade)) {
                mat.setBlendingMode(if (opaque) BlendingMode.OPAQUE else BlendingMode.TRANSPARENT)
                mat.setDepthWrite(opaque)
            }
            mat.setBaseColor(Color4(1f, 1f, 1f, if (opaque) 1f else fade))
            skyDome?.enabled = fade > 0f
            appliedSkyFade = fade
            finder?.invalidate()
        }
    }

    fun sync(state: SetState) {
        val old = previous
        if (old != null && old.props === state.props && old.camera == state.camera && old.stageOrigin == state.stageOrigin &&
            old.focal == state.focal && old.aspectScope == state.aspectScope &&
            old.displayedFinder == state.displayedFinder && old.style == state.style &&
            old.mrPipVisible == state.mrPipVisible && old.space == state.space &&
            old.tableView == state.tableView && old.tableAlignment == state.tableAlignment && old.recenterSeq == state.recenterSeq &&
            (studio || old.board === state.board && old.anchorShotId == state.anchorShotId &&
                old.recalledShotId == state.recalledShotId && old.axisGuideVisible == state.axisGuideVisible &&
                old.activeMotionPlayback?.shotId == state.activeMotionPlayback?.shotId) &&
            old.fullSet == state.fullSet && old.selected == state.selected && old.tablePick == state.tablePick &&
            old.construction == state.construction && old.adjustment == state.adjustment
        ) return

        applyStudioFinish(state.style)
        if (previous?.style != state.style || previous?.hasScene != state.hasScene) {
            val fill = if (state.hasScene) studioFill(state.style) else StudioFill(V3(1f, .96f, .90f), 550f)
            fillEntity.pose.setEulerAngles(when {
                !state.hasScene -> EulerAngles(-90f, 0f, 0f)
                else -> fillAngles(state.style).angles()
            })
            fillLight.color = Color4(fill.rgb.x, fill.rgb.y, fill.rgb.z, 1f)
            fillLight.intensity = fill.lux
            floorGrid.enabled = state.hasScene && (!studio || travelProgress < .65f)
            miniCamRoot?.enabled = state.hasScene
            miniCamStem?.enabled = state.hasScene
        }
        openingMarks.enabled = state.hasScene && !state.fullSet && (!studio || travelProgress < .65f)
        val scale = if (studio) {
            prepareSky(state.style)
            val origin = LensStageStore.liveStudioOrigin(state) ?: StageOrigin.at(state.camera)
            framedStudioOrigin = origin
            val frame = stageTransitionFrame(travelProgress,
                handoffAnchor ?: TableAnchor.calibrated(state.miniatureScale), origin,
                state.miniatureDeck)
            applyStageFrame(frame)
            setSkyFade(frame.skyAlpha)
            frame.scale
        } else {
            val scale = state.miniatureScale
            if (old?.tableView != state.tableView || old.recenterSeq != state.recenterSeq ||
                old.tableAlignment != state.tableAlignment || old.tableSurfaceY != state.tableSurfaceY) {
                world.pose.setPosition(Vector3(0f, state.tableSurfaceY, state.tableView.depth))
                world.pose.setEulerAngles(EulerAngles(state.tableTilt, -9f, 0f))
            }
            syncDeskContact(state)
            syncDeck(state.miniatureDeck)
            if (lastScale != scale) world.pose.setScaleVector(Vector3(scale))
            scale
        }
        if (previous?.camera != state.camera || previous?.focal != state.focal) syncMiniCamera(state)
        syncFinder(state)
        if (!studio) {
            if (old == null || old.board !== state.board || old.anchorShotId != state.anchorShotId ||
                old.recalledShotId != state.recalledShotId || old.hasScene != state.hasScene) syncShotPins(state)
            if (old == null || old.board !== state.board || old.anchorShotId != state.anchorShotId ||
                old.recalledShotId != state.recalledShotId || old.hasScene != state.hasScene ||
                old.activeMotionPlayback?.shotId != state.activeMotionPlayback?.shotId) syncMotionPaths(state)
            if (old == null || old.props !== state.props || old.axisGuideVisible != state.axisGuideVisible) syncActionAxis(state)
        }

        if (previous?.props !== state.props) {
            val shadowLights = realtimeShadowLights(state.props)
            val live = state.props.mapTo(mutableSetOf()) { it.id }
            for (id in objects.keys - live) {
                lights.remove(id)
                objects.remove(id)?.destroy()
                propModels.remove(id)
                releasePropMeshes(id)
                lampGuides.remove(id)?.let { destroyLampGuide(it) }
            }
            for (prop in state.props) {
                val oldProp = old?.props?.find { it.id == prop.id }
                val modelChanged = objects.containsKey(prop.id) &&
                    (propModels[prop.id] != prop.model || oldProp?.buildRole != prop.buildRole)
                if (modelChanged) {
                    lights.remove(prop.id)
                    objects.remove(prop.id)?.destroy()
                    releasePropMeshes(prop.id)
                    lampGuides.remove(prop.id)?.let { destroyLampGuide(it) }
                }
                val node = objects.getOrPut(prop.id) { instantiate(prop, state) }
                if (modelChanged || oldProp != prop) {
                    node.pose.setPosition(prop.position.vector())
                    node.pose.setEulerAngles(prop.rotation.angles())
                    node.pose.setScaleVector(Vector3(prop.scale))
                    syncLampGuide(prop)
                }
                prop.lamp?.let { settings ->
                    val light = lights.getValue(prop.id)
                    if (oldProp?.lamp?.beam != settings.beam) {
                        light.outerAngle = settings.beam.outerAngle
                        light.innerAngle = settings.beam.innerAngle
                    }
                    val rgb = settings.rgb
                    light.color = Color4(rgb.x, rgb.y, rgb.z, 1f)
                    light.intensity = settings.intensity * scale * scale
                    light.attenuationRadius = SPOT_RANGE * scale
                    light.shadowClippingPlaneType = ShadowClippingPlaneType.Fixed(SPOT_NEAR * scale, SPOT_RANGE * scale)
                }
            }
            for ((id, light) in lights) if (id !in shadowLights && light.castsShadowEnabled) light.castsShadowEnabled = false
            for (id in shadowLights) lights.getValue(id).let { if (!it.castsShadowEnabled) it.castsShadowEnabled = true }
        }
        if (!studio && old != null && (old.activePick != state.activePick ||
                state.activePick == TablePick.SELECTED && old.selected != state.selected)) {
            // Update only affected collision leaves. Keep mesh resources and the actor's pose.
            for (prop in state.props) {
                val enabled = prop.canPick(state.activePick, state.selected)
                if (enabled != prop.canPick(old.activePick, old.selected)) {
                    objects[prop.id]?.let { setPickable(it, enabled) }
                }
            }
        }
        if (lastScale != scale && previous?.props === state.props) refreshLightScale(state, scale)
        syncConstruction(state, scale)
        applySceneAdjustment(state, scale)
        if (old == null || old.props !== state.props || old.adjustment !== state.adjustment ||
            old.fullSet != state.fullSet || old.construction?.generation != state.construction?.generation
        ) syncActorContacts(state)
        if (previous?.selected != state.selected || previous?.props !== state.props || lastScale != scale) {
            syncSelectionGuide(state)
        }
        if (old == null || old.props !== state.props || old.style != state.style || old.fullSet != state.fullSet ||
            old.construction != state.construction || old.adjustment != state.adjustment
        ) finder?.invalidate()
        previous = state
        lastScale = scale
        if (!studio) captureLiveTable()
    }

    private fun syncFinder(state: SetState) {
        val visible = if (studio) hudVisible && state.monitorVisible else state.captureMrPip
        if (!studio && visible && finder == null) {
            val monitor = Entity().also { root.addChild(it) }
            finder = Viewfinder(monitor, stageSet, tabletop = true).also { it.initialize() }
        }
        finder?.apply {
            if (studio || visible) {
                lens(state.focal)
                pose(LensStageStore.liveCamera(state))
                setAspectScope(state.aspectScope)
            }
            setVisible(visible)
        }
    }

    private fun makeGuideInteractive(entity: Entity, name: String) {
        entity.setName(name)
        entity.createCollisionShapes(false)
        entity.components.set(InteractableComponent())
        entity.components.set(HoverEffectComponent())
    }

    private fun guideMaterial(color: Color4): UnlitMaterial =
        own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(color)
        }

    private fun guideBox(parent: Entity, position: V3, size: V3, mat: UnlitMaterial): Entity = Entity().also {
        parent.addChild(it)
        it.pose.setPosition(position.vector())
        it.pose.setScaleVector(size.vector())
        it.components.set(ModelComponent(mesh(Solid.BOX), mat))
    }

    private fun syncShotPins(state: SetState) {
        val shotIds = state.board.mapTo(mutableSetOf()) { it.id }
        for (id in shotPins.keys - shotIds) shotPins.remove(id)?.root?.destroy()
        val offsets = mutableMapOf<V3, Int>()
        for (shot in state.board) {
            val pin = shotPins.getOrPut(shot.id) {
                val marker = Entity().also { stageGuides.addChild(it) }
                val body = guideBox(marker, V3(y = .27f), V3(.26f, .17f, .23f), shotPinMaterial)
                val lens = guideBox(marker, V3(0f, .27f, -.15f), V3(.14f, .12f, .10f), shotPinMaterial)
                makeGuideInteractive(body, "shot-pin-${shot.id}")
                makeGuideInteractive(lens, "shot-pin-${shot.id}")
                val highlight = guideBox(marker, V3(y = .373f), V3(.065f, .04f, .065f), shotHighlightMaterial)
                ShotPin(marker, highlight)
            }
            val position = mrTableCameraPosition(shot.camera.position)
            val slot = offsets.getOrDefault(position, 0)
            offsets[position] = slot + 1
            pin.root.pose.setPosition((position + V3(y = .22f * slot)).vector())
            pin.root.pose.setEulerAngles(EulerAngles(0f, shot.camera.yaw, 0f))
            pin.root.enabled = state.hasScene
            pin.highlight.enabled = shot.id == state.anchorShotId || shot.id == state.recalledShotId
        }
    }

    private fun syncActionAxis(state: SetState) {
        val axis = if (state.axisGuideVisible) computeActionAxis(state.props) else null
        if (axis == null) {
            actionAxisStrip?.enabled = false
            return
        }
        val strip = actionAxisStrip ?: guideBox(stageGuides, V3(), V3(1f, 1f, 1f),
            guideMaterial(Color4(1f, .73f, .37f, .67f))).also { actionAxisStrip = it }
        val direction = frustumRayOrientation(axis.b.x - axis.a.x, 0f, axis.b.z - axis.a.z)
        val center = ((axis.a + axis.b) * .5f).copy(y = .009f)
        strip.pose.setPosition(center.vector())
        strip.pose.setEulerAngles(EulerAngles(0f, direction.yawDeg, 0f))
        strip.pose.setScaleVector(Vector3(.035f, .008f, direction.length + .64f))
        strip.enabled = true
    }

    private fun syncMotionPaths(state: SetState) {
        val tracks = if (state.hasScene) state.board.mapNotNull { shot ->
            shot.motion?.samples?.takeIf { it.size >= 2 }?.let { shot.id to it }
        }.toMap() else emptyMap()
        for (id in motionPaths.keys - tracks.keys) motionPaths.remove(id)?.root?.destroy()
        for ((id, samples) in tracks) {
            val highlighted = id == state.activeMotionPlayback?.shotId || id == state.recalledShotId || id == state.anchorShotId
            val material = if (highlighted) shotHighlightMaterial else motionPathMaterial
            var path = motionPaths[id]
            if (path == null || path.samples != samples) {
                path?.root?.destroy()
                val root = Entity().also { stageGuides.addChild(it) }
                val points = samples.map { mrTableCameraPosition(it.camera.position) + V3(y = .27f) }
                val segments = points.zipWithNext().mapNotNull { (from, to) ->
                    val direction = frustumRayOrientation(to.x - from.x, to.y - from.y, to.z - from.z)
                    if (direction.length < .001f) null else {
                        guideBox(root, (from + to) * .5f, V3(.022f, .022f, direction.length + .008f), material).also {
                            it.pose.setEulerAngles(EulerAngles(direction.pitchDeg, direction.yawDeg, 0f))
                        }
                    }
                }.ifEmpty { listOf(guideBox(root, points.first(), V3(.038f, .038f, .038f), material)) }
                path = MotionPath(root, segments, samples, highlighted)
                motionPaths[id] = path
            }
            if (path.highlighted != highlighted) {
                path.segments.forEach { it.components.set(ModelComponent(mesh(Solid.BOX), material)) }
                path.highlighted = highlighted
            }
        }
    }

    private fun refreshLightScale(state: SetState, scale: Float) {
        for (prop in state.props) {
            val lamp = prop.lamp ?: continue
            val light = lights[prop.id] ?: continue
            light.intensity = lamp.intensity * scale * scale
            light.attenuationRadius = SPOT_RANGE * scale
            light.shadowClippingPlaneType = ShadowClippingPlaneType.Fixed(SPOT_NEAR * scale, SPOT_RANGE * scale)
        }
    }

    fun advanceSceneAdjustment(state: SetState, progress: Float) {
        applySceneAdjustment(state, lastScale, progress)
        finder?.invalidate()
    }

    private fun applySceneAdjustment(state: SetState, scale: Float, progress: Float? = null) {
        val active = state.adjustment
        val stale = renderedAdjustment
        if (active == null && stale == null) return
        val changed = active !== stale
        if (changed) adjustmentProgress = 0f
        if (progress != null) adjustmentProgress = progress
        if (!changed && progress == null && previous?.props === state.props && lastScale == scale) return

        val touched = active?.before.orEmpty().keys + stale?.before.orEmpty().keys
        val eased = easeBuild(adjustmentProgress)
        for (prop in state.props) {
            if (prop.id !in touched) continue
            val node = objects[prop.id] ?: continue
            val old = active?.before?.get(prop.id)
            val rp = if (old == null || eased >= 1f) prop else {
                val shortYaw = SliderMath.normalizeYaw(prop.rotation.y - old.rotation.y)
                prop.copy(
                    position = old.position * (1f - eased) + prop.position * eased,
                    rotation = (old.rotation * (1f - eased) + prop.rotation * eased).copy(y = old.rotation.y + shortYaw * eased),
                    scale = old.scale + (prop.scale - old.scale) * eased,
                    lamp = prop.lamp?.let { lamp ->
                        val intensity = old.lamp?.intensity ?: lamp.intensity
                        lamp.copy(intensity = intensity + (lamp.intensity - intensity) * eased)
                    }
                )
            }
            node.pose.setPosition(rp.position.vector())
            node.pose.setEulerAngles(rp.rotation.angles())
            node.pose.setScaleVector(Vector3(rp.scale))
            val lamp = rp.lamp
            if (lamp != null) {
                val rgb = old?.lamp?.rgb?.let { it * (1f - eased) + lamp.rgb * eased } ?: lamp.rgb
                lights[prop.id]?.let {
                    it.color = Color4(rgb.x, rgb.y, rgb.z, 1f)
                    it.intensity = lamp.intensity * scale * scale
                }
                syncLampGuide(rp, tint = rgb)
            }
            if (rp.id == state.selected) selectionRoot?.pose?.setPosition(Vector3(rp.position.x, 0f, rp.position.z))
        }
        renderedAdjustment = active
    }

    fun advanceConstruction(state: SetState, elapsed: Float) {
        val active = state.construction ?: return
        syncConstruction(state, lastScale, active.copy(elapsed = elapsed.coerceAtMost(active.duration)))
        finder?.invalidate()
    }

    private fun syncConstruction(state: SetState, worldScale: Float, frame: BuildPlayback? = null) {
        val last = renderedConstruction
        val active = frame ?: state.construction?.let { requested ->
            last?.takeIf { it.generation == requested.generation && it.elapsed > requested.elapsed } ?: requested
        }
        if (active == null && last == null) return
        val propsChanged = previous?.props !== state.props || lastScale != worldScale
        if (active == last && !propsChanged) return
        val touched = active?.ids.orEmpty() + last?.ids.orEmpty()
        for (prop in state.props) {
            if (prop.id !in touched) continue
            val playback = active?.takeIf { prop.id in it.ids }
            val lamp = prop.lamp
            if (lamp != null) {
                val gain = playback?.let(::buildLightGain) ?: 1f
                val oldGain = last?.takeIf { prop.id in it.ids }?.let(::buildLightGain) ?: 1f
                if (gain != oldGain || propsChanged) {
                    lights[prop.id]?.intensity = lamp.intensity * worldScale * worldScale * gain
                    syncLampGuide(prop, gain)
                }
            } else {
                val propIndex = playback?.staggerOrder?.indexOf(prop.id)?.coerceAtLeast(0) ?: 0
                for (node in buildNodes[prop.id].orEmpty()) {
                    val growth = playback?.let { buildGrowth(it, prop.buildRole, node.tier, propIndex) } ?: BuildGrowth(1f, 1f, true)
                    if (growth == node.growth) continue
                    node.entity.pose.setPosition(Vector3(0f, growth.offsetY(node.pivotY), 0f))
                    node.entity.pose.setScaleVector(Vector3(growth.scaleXZ, growth.scaleY, growth.scaleXZ))
                    if (node.growth.visible != growth.visible) node.entity.enabled = growth.visible
                    node.growth = growth
                }
            }
        }
        renderedConstruction = active
    }

    private fun ensureBeamTexture(): TextureResource {
        beamTexture?.let { return it }
        if (studio) {
            return texture(StudioBeam.texture(), StudioBeam.TEXTURE_WIDTH, StudioBeam.TEXTURE_HEIGHT,
                "lensstage_soft_light").also { beamTexture = it }
        }
        val coneMesh = mesh(Solid.CONE)
        // Inspect CONE vertex UVs so gradient stays bright near apex (highest Y) and fades to 0 at flared base.
        val apexAtLowV = runCatching {
            val pos = coneMesh.getPositions() ?: floatArrayOf()
            val uv = coneMesh.getUv0() ?: floatArrayOf()
            var maxY = Float.NEGATIVE_INFINITY
            var apexV = 0f
            val n = minOf(pos.size / 3, uv.size / 2)
            for (i in 0 until n) {
                val y = pos[i * 3 + 1]
                if (y > maxY) {
                    maxY = y
                    apexV = uv[i * 2 + 1]
                }
            }
            if (n == 0) true else apexV < 0.5f
        }.getOrDefault(true)

        val w = 32
        val h = 128
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            val pixels = IntArray(w * h)
            for (row in 0 until h) {
                val vNorm = row / (h - 1f)
                // TextureResource flips Bitmap top-to-bottom relative to cone UV V, so invert gradient row order.
                val distFromApex = if (apexAtLowV) (1f - vNorm) else vNorm
                val apexSoft = (distFromApex / 0.04f).coerceIn(0f, 1f)
                val falloff = Math.pow((1f - distFromApex).coerceIn(0f, 1f).toDouble(), 1.85).toFloat()
                val edgeFade = ((0.94f - distFromApex) / 0.16f).coerceIn(0f, 1f)
                val alpha = (apexSoft * falloff * edgeFade * 255f).toInt().coerceIn(0, 255)
                val argb = (alpha shl 24) or 0x00FFFFFF
                pixels.fill(argb, row * w, (row + 1) * w)
            }
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            own(TextureResource.create(bmp, mipmappedTexture("lensstage_table_beam"))).also { beamTexture = it }
        } finally {
            bmp.recycle()
        }
    }

    private fun makeStudioBeam(): MeshResource {
        val beam = StudioBeam.mesh()
        val model = MeshModel(beam.positions.map { it.vector() }, beam.indices,
            uv0 = beam.uv.map { (u, v) -> Vector2(u, v) })
        return own(MeshResource.createWithMeshModel(model,
            BoundingBox(Vector3(0f, 0f, -.5f), Vector3(.5f)), "lensstage_soft_beam"))
    }

    private fun createLampGuide(prop: Prop): LampGuide {
        val diameter = when ((prop.model as? Model.Stock)?.asset) {
            Asset.AMBER -> 0.25f
            Asset.CYAN -> 0.31f
            Asset.SOFT -> 0.37f
            else -> 0.29f
        }
        val guideRoot = Entity()
        stageGuides.addChild(guideRoot)
        // The disc is an editing handle. The volumetric beam and light remain independent.
        if (studio) guideRoot.enabled = false

        val discMat = UnlitMaterial.create().apply { setApplyToneMapping(false) }.also { it.toGlobal() }
        val disc = Entity()
        guideRoot.addChild(disc)
        disc.pose.setPosition(Vector3(0f, 0f, -0.008f))
        disc.pose.setEulerAngles(EulerAngles(90f, 0f, 0f))
        disc.pose.setScaleVector(Vector3(diameter, 0.012f, diameter))
        disc.components.set(ModelComponent(mesh(Solid.CYLINDER), discMat))

        val beamTex = ensureBeamTexture()
        val beamMat = UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
            setDepthWrite(false)
            setCullingMode(if (studio) MaterialCullingMode.BACK else MaterialCullingMode.NONE)
            setApplyToneMapping(false)
            setBaseColorTextureParameter(MaterialTextureParameter(beamTex, trilinearSampler()))
        }.also { it.toGlobal() }
        val beamRoot = if (studio) Entity().also { stageBeams.addChild(it) } else guideRoot
        val beam = Entity()
        beamRoot.addChild(beam)
        if (!studio) {
            beam.pose.setPosition(Vector3(0f, 0f, -TABLE_LAMP_GUIDE_LENGTH * 0.5f - 0.012f))
            beam.pose.setEulerAngles(EulerAngles(90f, 0f, 0f))
        }
        beam.components.set(ModelComponent(if (studio) studioBeam else mesh(Solid.CONE), beamMat))

        return LampGuide(guideRoot, discMat, beamRoot, beam, beamMat)
    }

    private fun syncLampGuide(prop: Prop, gain: Float = 1f, tint: V3? = null) {
        val settings = prop.lamp ?: return
        val guide = lampGuides.getOrPut(prop.id) { createLampGuide(prop) }
        guide.root.pose.setPosition(prop.position.vector())
        guide.root.pose.setEulerAngles(prop.rotation.angles())
        guide.root.pose.setScaleVector(Vector3(prop.scale))
        if (studio) {
            guide.beamRoot.pose.setPosition(prop.position.vector())
            guide.beamRoot.pose.setEulerAngles(prop.rotation.angles())
            guide.beamRoot.pose.setScaleVector(Vector3(prop.scale))
        }

        val rgb = tint ?: settings.rgb
        val intensity = settings.intensity * gain
        val power = (intensity / 15000f).coerceIn(0f, 1f)
        val discGain = when {
            studio -> if (intensity <= 10f) .07f else .14f + .23f * power
            intensity <= 10f -> .22f
            else -> .62f + .38f * power
        }
        val dr = (rgb.x + (1f - rgb.x) * 0.35f) * discGain
        val dg = (rgb.y + (1f - rgb.y) * 0.35f) * discGain
        val db = (rgb.z + (1f - rgb.z) * 0.35f) * discGain
        guide.discMat.setBaseColor(Color4(dr, dg, db, 1f))

        val lit = intensity > 10f
        guide.beamEntity.enabled = lit
        if (lit) {
            val aperture = tan(radians(settings.beam.outerAngle / 2f))
            val length = if (studio) StudioBeam.length(prop.position.y, prop.rotation.x) else TABLE_LAMP_GUIDE_LENGTH
            val diameter = if (studio) length * 2f * aperture else 1.92f * aperture / tan(radians(SPOT_OUTER / 2f))
            val scale = if (studio) Vector3(diameter, diameter, length) else Vector3(diameter, length, diameter)
            guide.beamEntity.pose.setScaleVector(scale)
            if (studio) {
                guide.beamLength = length
                guide.beamColor = Color4(rgb.x, rgb.y, rgb.z, StudioBeam.materialOpacity(power) * gain)
                guide.facing = null
                val eye = studioEye ?: world.convertPositionFrom(Vector3(0f, STAGE_EYE_HEIGHT, 0f), null)
                faceBeam(guide, eye)
            } else guide.beamMat.setBaseColor(Color4(rgb.x, rgb.y, rgb.z, (.20f + .12f * power) * gain))
        }
    }

    private fun faceBeam(guide: LampGuide, eye: Vector3) {
        if (!guide.beamEntity.selfEnabled) return
        val local = guide.beamRoot.convertPositionFrom(eye, world).point()
        val facing = StudioBeam.facing(local, guide.beamLength)
        val prior = guide.facing
        if (prior != null && kotlin.math.abs(MotionTranslator.wrapAngle(facing.roll - prior.roll)) < .2f &&
            kotlin.math.abs(facing.opacity - prior.opacity) < .01f && (facing.opacity == 0f) == (prior.opacity == 0f)
        ) return
        if (facing.opacity > 0f) guide.beamEntity.pose.setEulerAngles(EulerAngles(0f, 0f, facing.roll))
        val color = guide.beamColor
        guide.beamMat.setBaseColor(Color4(color.red, color.green, color.blue, color.alpha * facing.opacity))
        guide.facing = facing
    }

    private fun destroyLampGuide(guide: LampGuide) {
        if (studio && guide.beamRoot.valid) guide.beamRoot.destroy()
        if (guide.root.valid) guide.root.destroy()
        if (guide.discMat.valid) guide.discMat.close()
        if (guide.beamMat.valid) guide.beamMat.close()
    }

    private val contactSurfaces = mutableMapOf<Int, List<ContactSurface>>()
    private class SoleShadow(val sole: V3, val entity: Entity, var contact: FootContact? = null)
    private val soleShadows = mutableMapOf<Int, List<SoleShadow>>()
    private val contactMesh by lazy { own(MeshResource.createPlane(1f, 1f)) }
    private val contactMaterial by lazy {
        val size = 64
        val pixels = IntArray(size * size) { i ->
            val x = (i % size + .5f) * 2f / size - 1f
            val y = (i / size + .5f) * 2f / size - 1f
            val falloff = (1f - x * x - y * y).coerceAtLeast(0f)
            (142f * falloff * falloff * falloff * falloff).toInt() shl 24
        }
        val map = texture(pixels, size, size, "lensstage_sole_shadow")
        own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setApplyToneMapping(false)
            setBaseColor(Color4.WHITE)
            setBaseColorTextureParameter(MaterialTextureParameter(map, trilinearSampler()))
        }
    }

    fun settleActorAfterDrag(id: Int, gesture: Any?) {
        val props = LensStageStore.state.value.props
        val actor = props.firstOrNull { it.id == id && it.actorAsset != null } ?: return
        val grounded = settleActor(actor, props, contactSurfaces)
        if (grounded != actor) LensStageStore.edit(id, gesture) { if (it == actor) grounded else it }
    }

    private fun syncActorContacts(state: SetState) {
        val moving = state.adjustment?.before.orEmpty()
        val movingFloor = moving.keys.any { it in contactSurfaces }
        for (actor in state.props) {
            val shadows = soleShadows[actor.id] ?: continue
            for (shadow in shadows) {
                // During a scene edit, transforms interpolate independently of the target props.
                val contact = if (movingFloor || actor.id in moving) null else {
                    footContact(actor, shadow.sole, state.props, contactSurfaces, state.miniatureDeck)
                        ?.takeIf { state.construction == null || actor.position.y == 0f && it.lift * actor.scale <= .0051f }
                }
                if (contact == shadow.contact) continue
                shadow.contact = contact
                shadow.entity.enabled = contact != null
                if (contact != null) {
                    shadow.entity.pose.setPosition(shadow.sole.copy(y = contact.lift).vector())
                    shadow.entity.pose.setScaleVector(Vector3(contact.radius * 2f))
                }
            }
        }
    }

    private fun setPickable(entity: Entity, enabled: Boolean) {
        if (entity.getName().startsWith("prop-") && entity.components.get<ModelComponent>() != null) {
            if (enabled && entity.components.get<InteractableComponent>() == null) {
                entity.createCollisionShapes(false)
                entity.components.set(InteractableComponent())
                entity.components.set(HoverEffectComponent())
            } else if (!enabled && entity.components.get<InteractableComponent>() != null) {
                entity.components.remove(HoverEffectComponent::class.java)
                entity.components.remove(InteractableComponent::class.java)
                entity.components.remove(CollisionComponent::class.java)
            }
        }
        entity.getChildren().forEach { setPickable(it, enabled) }
    }

    private fun instantiate(prop: Prop, state: SetState): Entity {
        propModels[prop.id] = prop.model
        val node = Entity()
        stageSet.addChild(node)
        val name = "prop-${prop.id}"
        node.setName(name)
        val model = when (val spec = prop.model) {
            is Model.Stock -> Entity.load("asset://models/${spec.asset.name.lowercase()}.glb")
            is Model.Blueprint -> primitive(spec.root)
            is Model.CodeMesh -> codeMeshEntity(prop.id, spec, prop.buildRole)
        }
        if (prop.model is Model.CodeMesh || prop.lamp != null) {
            node.addChild(model)
        } else {
            val growingRoot = Entity()
            node.addChild(growingRoot)
            growingRoot.addChild(model)
            val pivot = propBounds(Prop(prop.id, prop.model, V3())).min.y
            buildNodes[prop.id] = listOf(BuildNode(growingRoot, pivot, 0))
            // Siblings of the GLB inherit construction and motion but skip prepare() and hit tests.
            actorSoles[prop.actorAsset]?.let { soles ->
                soleShadows[prop.id] = soles.map { sole ->
                    val shadow = Entity()
                    growingRoot.addChild(shadow)
                    shadow.enabled = false
                    shadow.pose.setEulerAngles(EulerAngles(-90f, 0f, 0f))
                    shadow.components.set(ModelComponent(contactMesh, contactMaterial))
                    SoleShadow(sole, shadow)
                }
            }
        }
        fun prepare(entity: Entity) {
            entity.components.get<ModelComponent>()?.let { component ->
                if (prop.model is Model.Stock) {
                    for (index in 0 until component.materials.size) {
                        val original = component.materials[index] as? PhysicallyBasedMaterial
                        val base = original?.getBaseColor()?.let { V3(it.red, it.green, it.blue) } ?: V3(.75f, .74f, .72f)
                        val glow = original?.getEmissiveColor()?.let { V3(it.red, it.green, it.blue) } ?: V3()
                        val emission = maxOf(glow.x, glow.y, glow.z)
                        component.materials[index] = if (prop.lamp != null) {
                            val (tint, finish) = spotlightHousing
                            pbrColorMaterial(tint.x, tint.y, tint.z, requireNotNull(finish))
                        } else if (emission > .05f) {
                            resolveMaterial(.75f, glow * (1f / emission), emission)
                        } else resolveMaterial(.75f, base, 0f)
                    }
                }
                entity.components.set(DynamicShadowComponent(true, true))
                if (prop.buildRole != BuildRole.SHELL) {
                    entity.setName(name)
                }
            }
            entity.getChildren().forEach(::prepare)
        }
        prepare(model)
        if (studio && prop.lamp != null) model.enabled = false
        if (prop.canPick(if (studio) TablePick.ALL else state.activePick, state.selected)) {
            setPickable(model, true)
        }
        if (prop.lamp != null) {
            val lamp = SpotLightComponent(
                color = Color4.WHITE, intensity = 1f, attenuationRadius = SPOT_RANGE,
                innerAngle = SPOT_INNER, outerAngle = SPOT_OUTER, castsShadowEnabled = false
            )
            node.components.set(lamp)
            lights[prop.id] = lamp
        }
        return node
    }

    private fun codeMeshEntity(propId: Int, spec: Model.CodeMesh, role: BuildRole): Entity {
        val relief = PlasterRelief(spec, role)
        contactSurfaces[propId] = spec.contactSurfaces()
        val rootNode = Entity()
        val allocated = propMeshes.getOrPut(propId) { mutableListOf() }
        val pieces = mutableListOf<BuildNode>()
        spec.parts.forEachIndexed { partIdx, part ->
            val vCount = part.positions.size / 3
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var maxZ = Float.NEGATIVE_INFINITY
            val positions = List(vCount) { i ->
                val x = part.positions[i * 3]
                val y = part.positions[i * 3 + 1]
                val z = part.positions[i * 3 + 2]
                if (x < minX) minX = x; if (y < minY) minY = y; if (z < minZ) minZ = z
                if (x > maxX) maxX = x; if (y > maxY) maxY = y; if (z > maxZ) maxZ = z
                Vector3(x, y, z)
            }
            val normals = List(vCount) { i ->
                Vector3(part.normals[i * 3], part.normals[i * 3 + 1], part.normals[i * 3 + 2])
            }
            val indices = part.indices.toList()
            val center = Vector3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
            val halfExtent = Vector3(
                ((maxX - minX) * 0.5f).coerceAtLeast(0.005f),
                ((maxY - minY) * 0.5f).coerceAtLeast(0.005f),
                ((maxZ - minZ) * 0.5f).coerceAtLeast(0.005f)
            )
            val uv = List(vCount) { i ->
                val y = 3 * i + 1
                Vector2(relief.coordinate(part.positions[y], part.normals[y]), .5f)
            }
            val meshModel = MeshModel(positions, indices, normals, uv0 = uv)
            val meshRes = MeshResource.createWithMeshModel(
                meshModel,
                BoundingBox(center, halfExtent),
                "codecad_${propId}_$partIdx"
            ).also {
                it.toGlobal()
                allocated.add(it)
            }
            val child = Entity()
            child.components.set(ModelComponent(meshRes, resolveMaterial(part.shade, part.color, part.emissive, relief = true)))
            rootNode.addChild(child)
            pieces += BuildNode(child, part.pivotY, part.buildTier)
        }
        buildNodes[propId] = pieces
        return rootNode
    }

    private fun releasePropMeshes(propId: Int) {
        soleShadows.remove(propId)
        contactSurfaces.remove(propId)
        buildNodes.remove(propId)
        propMeshes.remove(propId)?.forEach { if (it.valid) it.close() }
    }

    private fun primitive(spec: Primitive): Entity = Entity().apply {
        pose.setPosition(spec.position.vector())
        pose.setEulerAngles(spec.rotation.angles())
        pose.setScaleVector(spec.size.vector())
        if (spec.shape != Solid.GROUP) {
            components.set(ModelComponent(mesh(spec.shape), resolveMaterial(spec.shade, spec.color, spec.emissive)))
        }
        spec.children.forEach { addChild(primitive(it)) }
    }

    private fun resolveMaterial(shade: Float, color: V3?, emissive: Float, relief: Boolean = false): Material {
        val (tint, finish) = setSurfaceMaterial(shade, color, emissive)
        val r = tint.x.coerceIn(0f, 1f)
        val g = tint.y.coerceIn(0f, 1f)
        val b = tint.z.coerceIn(0f, 1f)
        if (finish == null) {
            val key = ((r * 255f).toInt() shl 16) or ((g * 255f).toInt() shl 8) or (b * 255f).toInt()
            return unlitMaterials.getOrPut(key) {
                own(UnlitMaterial.create()).apply {
                    setApplyToneMapping(false)
                    setBaseColor(Color4(r, g, b, 1f))
                }
            }
        }
        return pbrColorMaterial(r, g, b, finish, relief)
    }

    private fun box(parent: Entity, center: V3, size: V3, shade: Float): Entity {
        val entity = Entity()
        parent.addChild(entity)
        entity.pose.setPosition(center.vector())
        entity.pose.setScaleVector(size.vector())
        entity.components.set(ModelComponent(mesh(Solid.BOX), material(shade)))
        entity.components.set(DynamicShadowComponent(false, true))
        return entity
    }

    private fun mesh(shape: Solid) = meshes.getOrPut(shape) {
        own(
            when (shape) {
                Solid.BOX -> MeshResource.createBox(Vector3(1f))
                Solid.SPHERE -> MeshResource.createSphere(.5f)
                Solid.CONE -> MeshResource.createCone(1f, .5f)
                Solid.CYLINDER -> MeshResource.createCylinder(1f, .5f)
                Solid.GROUP -> error("Group has no mesh")
            }
        )
    }

    private fun material(shade: Float) = pbrColorMaterial(shade, shade, shade)

    private fun pbrColorMaterial(r: Float, g: Float, b: Float,
                                 finish: SurfaceFinish = if (studio) SurfaceFinish(.81f, 0f) else surfaceFinish(r, g, b),
                                 relief: Boolean = false): PhysicallyBasedMaterial {
        val key = ((r * 255f).toInt() shl 16) or ((g * 255f).toInt() shl 8) or (b * 255f).toInt()
        val cache = if (relief) plasterMaterials else materials
        return cache.getOrPut(key to finish) {
            own(PhysicallyBasedMaterial.create()).apply {
                setBaseColor(Color4(r, g, b, 1f))
                if (relief) setBaseColorTextureParameter(MaterialTextureParameter(plasterRamp, trilinearSampler()))
                setRoughness(finish.roughness)
                setMetallic(finish.metallic)
                stabilizeHighlights()
            }
        }
    }

    private fun PhysicallyBasedMaterial.stabilizeHighlights() {
        setSpecularAntiAliasingThreshold(.15f)
        setSpecularAntiAliasingVariance(.18f)
    }

    private fun <T : Resource> own(value: T): T = value.also { resources.add(it); it.toGlobal() }

    override fun close() {
        if (liveTable === this) liveTable = null
        finder?.close()
        if (root.valid) root.destroy()
        motionPaths.clear()
        propMeshes.values.flatten().forEach { if (it.valid) it.close() }
        propMeshes.clear()
        buildNodes.clear()
        soleShadows.clear()
        contactSurfaces.clear()
        propModels.clear()
        lampGuides.values.forEach { guide ->
            if (guide.discMat.valid) guide.discMat.close()
            if (guide.beamMat.valid) guide.beamMat.close()
        }
        lampGuides.clear()
        resources.asReversed().forEach { if (it.valid) it.close() }
        resources.clear()
    }
}
