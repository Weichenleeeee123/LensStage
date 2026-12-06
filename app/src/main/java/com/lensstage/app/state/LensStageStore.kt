package com.lensstage.app.state

import android.content.Context
import android.util.Log
import com.lensstage.app.BuildConfig
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.MediaProvider
import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.ai.VertexMediaSettings
import com.lensstage.app.ai.VertexProxySettings
import com.lensstage.app.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val NO_SELECTION = -1

enum class Space { TABLE, STUDIO }
data class ShotArrival(val id: String, val atNanos: Long)
data class SetState(val props: List<Prop> = emptyList(), val selected: Int = NO_SELECTION,
                    val space: Space = Space.TABLE, val camera: Camera = Camera(),
                    val progress: Float = 0f, val shot: Shot? = null, val focal: Int = 24,
                    val style: Style = Style.RAIN, val script: String = "",
                    val board: List<Still> = emptyList(),
                    val recording: Boolean = false, val recordingElapsedMs: Long = 0L,
                    val recordingCount: Int = 0, val flashSeq: Long = 0L,
                    val viewfinderVisible: Boolean = true, val aspectScope: Boolean = false,
                    val onlineReady: Boolean = false, val fullSet: Boolean = true,
                    val buildGeneration: Int = 0, val construction: BuildPlayback? = null,
                    val buildSoundEnabled: Boolean = true, val adjustment: SceneAdjustment? = null,
                    val shotArrivals: Map<Int, ShotArrival> = emptyMap(),
                    internal val archivedShots: List<Still> = emptyList(),
                    val castImagePath: String? = null, val customStylePrompt: String = "",
                    val anchorShotId: String? = null) {
    val hasScene: Boolean get() = props.any { it.lamp == null }
    val hasCapturedShot: Boolean get() = board.any { it.image != null }
    internal fun boardSlot(number: Int): Int =
        Math.floorMod(number - (archivedShots.lastOrNull()?.number ?: 0) - 1, 3)

    val subject: Prop? get() = props.firstOrNull { it.id == selected }
    val miniatureDeck by lazy { tableDeck(props, fullSet) }
    val miniatureScale by lazy { tableScale(props, miniatureDeck) }
}

/** Claims each displayed shot once across the table and the full-scale stage. */
internal class StoryboardReveals {
    private val latestNumbers = IntArray(3)

    fun newSlots(state: SetState, includePending: Boolean = false): List<Int> = buildList {
        for (frame in state.board.asReversed()) {
            if (!includePending && frame.image == null) continue
            val slot = state.boardSlot(frame.number)
            if (frame.number <= latestNumbers[slot]) continue
            latestNumbers[slot] = frame.number
            add(slot)
        }
    }.sorted()
}

/** All window instances and the Stage use the same application-process store. */
object LensStageStore {
    private val initialConfig = AiSettings(
        key = BuildConfig.DEFAULT_ARK_KEY,
        llmKey = BuildConfig.DEFAULT_LLM_KEY
    )
    private val mutable = MutableStateFlow(
        SetState(onlineReady = initialConfig.key.isNotBlank() || initialConfig.llmKey.isNotBlank())
    )
    val state = mutable.asStateFlow()
    internal val storyboardReveals = StoryboardReveals()
    // Transient and independent of SetState so ECS sampling never invalidates Compose.
    var tableAnchor: TableAnchor? = null
        private set

    internal fun rememberTableAnchor(anchor: TableAnchor?) {
        tableAnchor = anchor?.takeIf { it.valid }
    }
    private var shotStart = Camera()
    private var shotTime = 0f
    @Volatile
    var config = initialConfig
        private set
    fun configure(value: AiSettings) {
        config = value
        mutable.update { it.copy(onlineReady = value.key.isNotBlank() || value.llmKey.isNotBlank()) }
    }
    private const val MEDIA_PREFS = "media_connection"
    private val debugProxy = VertexProxySettings.fromDebugEnv(
        BuildConfig.DEFAULT_VERTEX_PROXY_URL, BuildConfig.DEFAULT_VERTEX_PROXY_ACCESS_TOKEN,
    )

    internal fun restoreMediaConnection(context: Context) {
        val prefs = context.getSharedPreferences(MEDIA_PREFS, Context.MODE_PRIVATE)
        val defaults = initialConfig.vertex
        val providerName = BuildConfig.DEFAULT_MEDIA_PROVIDER.ifBlank { prefs.getString("provider", null).orEmpty() }
        val provider = MediaProvider.entries.firstOrNull { it.name == providerName } ?: initialConfig.mediaProvider
        val saved = runCatching {
            VertexMediaSettings(
                project = prefs.getString("project", defaults.project).orEmpty(),
                region = prefs.getString("region", defaults.region) ?: defaults.region,
                imageModel = prefs.getString("image_model", defaults.imageModel) ?: defaults.imageModel,
                videoModel = prefs.getString("video_model", defaults.videoModel) ?: defaults.videoModel,
            )
        }.getOrDefault(defaults)
        val vertex = runCatching {
            VertexMediaSettings(
                project = BuildConfig.DEFAULT_VERTEX_PROJECT_ID.ifBlank { saved.project },
                region = BuildConfig.DEFAULT_VERTEX_REGION.ifBlank { saved.region },
                imageModel = BuildConfig.DEFAULT_VERTEX_IMAGE_MODEL.ifBlank { saved.imageModel },
                videoModel = BuildConfig.DEFAULT_VERTEX_VIDEO_MODEL.ifBlank { saved.videoModel },
                accessToken = BuildConfig.DEFAULT_VERTEX_ACCESS_TOKEN,
            )
        }.getOrElse {
            Log.w("LensStageMedia", "Ignoring invalid local .env Vertex configuration")
            saved
        }
        val proxy = debugProxy.takeIf { it.base.isNotBlank() } ?: runCatching {
            VertexProxySettings(prefs.getString("proxy_url", "").orEmpty())
        }.getOrDefault(VertexProxySettings())
        val restoredProxy = if (proxy.accessToken.isBlank() && proxy.base.isNotBlank()) {
            prefs.getString("proxy_credential", null)?.let {
                runCatching { VertexProxySettings(proxy.base, ProxyCredentialStore.open(proxy.base, it)) }
                    .getOrDefault(proxy)
            } ?: proxy
        } else proxy
        configure(initialConfig.withMedia(provider, vertex, restoredProxy))
    }

    internal fun saveConnection(context: Context, value: AiSettings) {
        val vertex = value.vertex
        val proxy = value.vertexProxy
        val prefs = context.getSharedPreferences(MEDIA_PREFS, Context.MODE_PRIVATE)
        val proxyCredential = when {
            proxy.base.isBlank() || proxy.accessToken.isBlank() -> null
            proxy.base.trimEnd('/') == debugProxy.base && proxy.accessToken == debugProxy.accessToken ->
                prefs.getString("proxy_credential", null)
                    .takeIf { prefs.getString("proxy_url", "")?.trimEnd('/') == debugProxy.base }
            else -> ProxyCredentialStore.seal(proxy.base, proxy.accessToken)
        }
        prefs.edit()
            .putString("provider", value.mediaProvider.name)
            .putString("project", vertex.project)
            .putString("region", vertex.region)
            .putString("image_model", vertex.imageModel)
            .putString("video_model", vertex.videoModel)
            .putString("proxy_url", proxy.base)
            .putString("proxy_credential", proxyCredential)
            .apply()
        configure(value)
    }

    fun style(value: Style) = mutable.update { it.copy(style=value) }
    internal fun restoreShotHistory(shots: List<Still>) = mutable.update { s ->
        s.copy(archivedShots = shots.sortedBy { it.number })
    }

    fun publish(frame: Still) = mutable.update { s ->
        if (s.archivedShots.any { it.id == frame.id }) {
            return@update s.copy(archivedShots = s.archivedShots.map { if (it.id == frame.id) frame else it })
        }
        val old = s.board.firstOrNull { it.id == frame.id }
        val arrived = old?.image == null && frame.image != null
        s.copy(
            board = (s.board.filterNot { it.id == frame.id } + frame).sortedBy { it.number },
            shotArrivals = if (arrived) s.shotArrivals + (s.boardSlot(frame.number) to ShotArrival(frame.id, System.nanoTime()))
                else s.shotArrivals
        )
    }
    internal fun pickInspiration(style: Style) {
        val scene = OfflineFilmSets.build(style)
        applyBlueprint(scene.props, OfflineFilmSets.title(style), scene.style, scene.camera)
    }

    fun applyBlueprint(props: List<Prop>, script: String, style: Style? = null, setup: CameraSetup? = null) = mutable.update { s ->
        val start = s.nextPropId()
        val next = props.mapIndexed { i,p -> p.copy(id=start+i) }
        val camera = setup ?: CameraPreset.WIDE.setup(next)
        s.copy(props = next, selected = (next.firstOrNull { it.buildRole == BuildRole.HERO } ?: next.firstOrNull())?.id ?: NO_SELECTION,
            script = script, style = style ?: s.style, fullSet = true,
            camera = camera.camera, focal = camera.focal, shot = null, adjustment = null)
            .let { updated ->
                if (next.isEmpty()) updated.copy(construction = null)
                else updated.startConstruction(next.mapTo(mutableSetOf()) { it.id }, fullSet = true)
            }
    }
    internal fun applyScenePatch(expected: SetState, patch: ScenePatch, refined: Pair<Int, Model.CodeMesh>? = null): Boolean {
        while (true) {
            val current = mutable.value
            if (current.props !== expected.props || current.style != expected.style) return false
            val revision = refined?.takeIf { (id, model) -> current.props.any { it.id == id && it.model != model } }
            val next = patch.apply(current.props, revision)
            val oldById = current.props.associateBy(Prop::id)
            val animated = next.mapNotNull { after ->
                val before = oldById[after.id] ?: return@mapNotNull null
                if (before.position != after.position || before.rotation != after.rotation ||
                    before.scale != after.scale || before.lamp != after.lamp) after.id to before else null
            }.toMap()
            val selected = current.selected.takeIf { id -> next.any { it.id == id } }
                ?: (sceneHero(next) ?: next.firstOrNull())?.id ?: NO_SELECTION
            var updated = current.copy(
                props = if (next == current.props) current.props else next,
                selected = selected, style = patch.style ?: current.style, construction = null,
                adjustment = animated.takeIf { it.isNotEmpty() }?.let(::SceneAdjustment)
            )
            if (revision != null && next.any { it.id == revision.first }) updated = updated.startConstruction(setOf(revision.first))
            if (mutable.compareAndSet(current, updated)) return true
        }
    }

    fun finishSceneAdjustment(expected: SceneAdjustment? = null) = mutable.update {
        if (expected != null && it.adjustment !== expected) it else it.copy(adjustment = null)
    }

    fun lens(mm: Int) {
        require(mm in listOf(24,50,85))
        mutable.update { it.copy(focal = mm) }
    }

    fun select(id: Int) = mutable.update { s ->
        if (s.selected != id && s.props.any { it.id == id }) s.copy(selected = id) else s
    }
    fun edit(id: Int, change: (Prop) -> Prop) = mutable.update { s ->
        if (s.props.none { it.id == id }) return@update s
        s.copy(props = s.props.map { if (it.id == id) change(it) else it }, selected = id, adjustment = null)
    }
    internal fun dragProp(id: Int, delta: V3) = edit(id) { moveStageProp(it, delta) }
    fun scaleBy(id: Int, factor: Float) {
        if (!factor.isFinite() || factor <= 0f) return
        edit(id) {
            if (it.lamp != null) it else it.copy(scale = SliderMath.clampScale(it.scale * factor))
        }
    }
    fun rotateYawBy(id: Int, deltaDegrees: Float) {
        if (!deltaDegrees.isFinite()) return
        edit(id) {
            it.copy(rotation = it.rotation.copy(y = SliderMath.normalizeYaw(it.rotation.y + deltaDegrees)))
        }
    }
    fun add(asset: Asset) = append { id -> stock(id, asset, V3(.24f, if (asset.family == Family.LIGHT) 2f else 0f, .65f)) }
    fun add(model: Model.Blueprint) = append { id -> Prop(id, model, V3(-1.32f,0f,.42f)) }
    fun add(model: Model.CodeMesh) = mutable.update { s ->
        val position = freePropPosition(model, s.props)
            ?: throw IllegalStateException("当前片场没有足够空位放置「${model.title}」")
        val prop = Prop(s.nextPropId(), model, position)
        s.copy(props = s.props + prop, selected = prop.id).startConstruction(setOf(prop.id))
    }
    fun replaceModel(id: Int, model: Model.CodeMesh) = mutable.update { s ->
        val original = s.props.firstOrNull { it.id == id } ?: return@update s
        if (original.model == model) return@update s
        s.copy(props = s.props.map { if (it.id == id) it.copy(model = model) else it }, selected = id)
            .startConstruction(setOf(id))
    }

    private fun SetState.startConstruction(ids: Set<Int>, fullSet: Boolean = false): SetState {
        val generation = buildGeneration + 1
        return copy(buildGeneration = generation, construction = BuildPlayback(generation, ids, fullSet))
    }

    fun advanceConstruction(generation: Int, elapsed: Float) = mutable.update { s ->
        val build = s.construction?.takeIf { it.generation == generation } ?: return@update s
        if (!elapsed.isFinite() || elapsed <= build.elapsed) return@update s
        s.copy(construction = build.copy(elapsed = elapsed).takeIf { elapsed < it.duration })
    }

    fun finishConstruction() = mutable.update { if (it.construction == null) it else it.copy(construction = null) }
    fun buildSound(enabled: Boolean) = mutable.update { it.copy(buildSoundEnabled = enabled) }
    private fun SetState.nextPropId() = (props.maxOfOrNull { it.id } ?: 0) + 1

    private fun append(make: (Int) -> Prop) = mutable.update { s ->
        val prop = make(s.nextPropId())
        s.copy(props = s.props + prop, selected = prop.id)
    }
    fun stage(entered: Boolean) = mutable.update { s ->
        s.copy(space = if (entered) Space.STUDIO else Space.TABLE, progress = 0f, shot = null, construction = null, adjustment = null)
    }
    internal fun markStudioReady(ready: Boolean) = mutable.update {
        it.copy(progress = if (ready) 1f else 0f)
    }
    fun move(right: Float, up: Float, forward: Float) = mutable.update {
        it.copy(camera = it.camera.translate(right,up,forward).bounded(), shot = null)
    }
    fun look(yaw: Float, pitch: Float) = mutable.update {
        it.copy(camera = it.camera.copy(yaw = it.camera.yaw+yaw, pitch = (it.camera.pitch+pitch).coerceIn(-80f,80f)), shot = null)
    }
    fun startShot(shot: Shot) {
        shotStart = state.value.camera
        shotTime = 0f
        mutable.update { it.copy(shot = shot) }
    }
    fun advanceShot(dt: Float) {
        val shot = state.value.shot ?: return
        shotTime = (shotTime + dt / 2.4f).coerceAtMost(1f)
        mutable.update { it.copy(camera = shotPose(shot, shotStart, shotTime).bounded(), shot = shot.takeIf { shotTime < 1f }) }
    }
    fun cameraPreset(preset: CameraPreset) = mutable.update {
        val setup = preset.setup(it.props)
        it.copy(camera = setup.camera, focal = setup.focal, shot = null)
    }
    fun resetCamera() = mutable.update {
        it.copy(camera = if (it.fullSet) CameraPreset.WIDE.setup(it.props).camera else Camera(), shot = null)
    }
    fun triggerFlash() = mutable.update { it.copy(flashSeq = it.flashSeq + 1L, construction = null, adjustment = null) }
    fun setRecording(active: Boolean, elapsedMs: Long = 0L, count: Int = 0) = mutable.update {
        it.copy(recording = active, recordingElapsedMs = elapsedMs, recordingCount = count)
    }
    fun toggleViewfinder() = mutable.update { it.copy(viewfinderVisible = !it.viewfinderVisible) }
    fun setViewfinderVisible(visible: Boolean) = mutable.update { it.copy(viewfinderVisible = visible) }
    fun toggleAspectScope() = mutable.update { it.copy(aspectScope = !it.aspectScope) }
    fun setAspectScope(scope: Boolean) = mutable.update { it.copy(aspectScope = scope) }
    fun deleteSelected() = mutable.update { s ->
        val index = s.props.indexOfFirst { it.id == s.selected }
        if (index < 0) return@update s
        val next = s.props.filterNot { it.id == s.selected }
        val remainingBuild = s.construction?.ids.orEmpty() - s.selected
        s.copy(
            props = next,
            selected = next.getOrNull(minOf(index, next.lastIndex))?.id ?: NO_SELECTION,
            construction = s.construction?.takeIf { remainingBuild.isNotEmpty() }?.copy(ids = remainingBuild),
            adjustment = null
        )
    }
    fun clearSet() = mutable.update {
        it.copy(props = emptyList(), selected = NO_SELECTION, fullSet = true, script = "",
            camera = Camera(), focal = 24, shot = null, construction = null, adjustment = null)
    }

    fun resetSet() = mutable.update { s ->
        s.copy(props = openingSet, selected = 2, fullSet = false, script = Style.RAIN.example, camera = Camera(), focal = 24, shot = null, construction = null, adjustment = null)
    }
}
