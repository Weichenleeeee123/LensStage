package com.lensstage.app.state

import android.content.Context
import android.util.Log
import com.lensstage.app.BuildConfig
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.DEFAULT_TRIAL_BASE
import com.lensstage.app.ai.MediaProvider
import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.ai.TrialClientIdentity
import com.lensstage.app.ai.TrialQuota
import com.lensstage.app.ai.TrialQuotaClient
import com.lensstage.app.ai.VertexMediaSettings
import com.lensstage.app.ai.VertexProxySettings
import com.lensstage.app.domain.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlin.math.abs

private const val NO_SELECTION = -1

enum class Space { TABLE, STUDIO }
data class ShotArrival(val id: String, val atNanos: Long)
data class MotionPlayback(
    val shotId: String,
    val samples: List<MotionSample>,
    val durationMs: Float,
    val elapsedMs: Float = 0f,
    val returnCamera: Camera,
    val returnFocal: Int,
    val returnAspectScope: Boolean,
)
data class SetState(val props: List<Prop> = emptyList(), val selected: Int = NO_SELECTION,
                    val space: Space = Space.TABLE, val camera: Camera = Camera(),
                    val progress: Float = 0f, val shot: Shot? = null, val focal: Int = 24,
                    val style: Style = Style.RAIN, val script: String = "",
                    val board: List<Still> = emptyList(),
                    val recording: Boolean = false, val recordingElapsedMs: Long = 0L,
                    val recordingCount: Int = 0, val flashSeq: Long = 0L,
                    val finderMode: FinderMode = FinderMode.IMMERSIVE, val aspectScope: Boolean = false,
                    val onlineReady: Boolean = false, val fullSet: Boolean = true,
                    val buildGeneration: Int = 0, val construction: BuildPlayback? = null,
                    val buildSoundEnabled: Boolean = true, val adjustment: SceneAdjustment? = null,
                    val shotArrivals: Map<Int, ShotArrival> = emptyMap(),
                    internal val archivedShots: List<Still> = emptyList(),
                    val castImagePath: String? = null, val customStylePrompt: String = "",
                    val anchorShotId: String? = null, val currentProjectId: String? = null,
                    val projects: List<SceneProjectInfo> = emptyList(),
                    val canUndo: Boolean = false, val canRedo: Boolean = false,
                    val developerCodeMode: Boolean = false, internal val sceneRevision: Long = 0L,
                    val builtInCastStyle: Style? = null,
                    internal val boardSlotOffset: Int? = null,
                    val mrPipVisible: Boolean = false,
                    val axisGuideVisible: Boolean = true,
                    internal val recalledShotId: String? = null,
                    internal val framingMode: FramingMode = FramingMode.LOCKED,
                    internal val seatedHeight: Float = 0f,
                    internal val seatedPitch: Float = 0f,
                    val motionDurationSec: Int = 5,
                    val pendingStartKeyframe: BlockingKeyframe? = null,
                    internal val openHistorySeq: Long = 0L,
                    val autoRenderStill: Boolean = true,
                    internal val anchorManuallyCleared: Boolean = false,
                    internal val draftBoardId: String? = null,
                    val activeMotionPlayback: MotionPlayback? = null,
                    val trialQuota: TrialQuota? = null,
                    internal val openSettingsSeq: Long = 0L,
                    internal val tablePick: TablePick = TablePick.ALL,
                    internal val tableAlignment: TableAlignment? = null,
                    internal val tableView: TableView = TableView.STANDARD,
                    internal val recenterSeq: Long = 0,
                    internal val monitorRight: Boolean = false,
                    internal val monitorAcross: Int = 0,
                    internal val monitorLift: Int = 0,
                    internal val fineDrag: Boolean = false,
                    internal val stageOrigin: StageOrigin? = null) {
    internal val activePick get() = when {
        tablePick == TablePick.SELECTED && (subject == null || subject?.buildRole == BuildRole.SHELL) -> TablePick.ALL
        tablePick == TablePick.CAST && props.none { it.actorAsset != null || it.lamp != null } -> TablePick.ALL
        else -> tablePick
    }
    val hasScene: Boolean get() = props.any { it.lamp == null }
    val displayedFinder get() = finderMode.effective(framingMode)
    val viewfinderVisible get() = displayedFinder != FinderMode.CLEAN
    val monitorVisible get() = displayedFinder == FinderMode.MONITOR
    internal val captureMrPip: Boolean get() = mrPipVisible && hasScene && space == Space.TABLE
    private val actionAxisReference by lazy {
        val reference = anchorShotId?.let(::findShot) ?: board.firstOrNull()
        reference?.let { shot -> computeActionAxis(props)?.let { it to shot.camera } }
    }
    internal val crossesActionAxis: Boolean get() = crossesActionAxisAt(camera)
    internal fun crossesActionAxisAt(camera: Camera): Boolean = actionAxisReference?.let { (axis, reference) ->
        isCrossingActionAxis(axis, reference, camera)
    } ?: false
    val hasCapturedShot: Boolean get() = board.any { it.image != null }
    internal fun latestStudioExposure(entryNumber: Int, dismissedId: String?): Still? =
        board.maxByOrNull(Still::number)?.takeIf { it.number > entryNumber && it.id != dismissedId }
    internal fun boardSlot(number: Int): Int =
        Math.floorMod(number - (boardSlotOffset ?: archivedShots.maxOfOrNull { it.number } ?: 0) - 1, 3)

    val subject: Prop? get() = props.firstOrNull { it.id == selected }
    val miniatureDeck by lazy { tableDeck(props, fullSet) }
    internal val tableSurfaceY get() = tableAlignment?.surfaceY(miniatureDeck, miniatureScale) ?: -.22f
    internal val tableTilt get() = if (tableAlignment == null) 15f else 0f
    val miniatureScale by lazy { tableScale(props, miniatureDeck) * tableView.zoom }
}

internal fun SetState.findShot(id: String): Still? =
    board.firstOrNull { it.id == id } ?: archivedShots.firstOrNull { it.id == id }

internal fun Camera.differsFrom(other: Camera, distance: Float, angle: Float): Boolean {
    val dx = position.x - other.position.x
    val dy = position.y - other.position.y
    val dz = position.z - other.position.z
    return dx * dx + dy * dy + dz * dz >= distance * distance ||
        abs(MotionTranslator.wrapAngle(yaw - other.yaw)) >= angle ||
        abs(pitch - other.pitch) >= angle || abs(MotionTranslator.wrapAngle(roll - other.roll)) >= angle
}

private data class StudioFrame(
    val base: SetState,
    val camera: Camera = base.camera,
    val origin: StageOrigin? = base.stageOrigin,
    val seatedHeight: Float = base.seatedHeight,
    val seatedPitch: Float = base.seatedPitch,
) {
    fun matches(state: SetState) = state.space == Space.STUDIO && state.progress == 1f &&
        base.framingMode == state.framingMode && base.camera == state.camera && base.stageOrigin == state.stageOrigin &&
        base.seatedHeight == state.seatedHeight && base.seatedPitch == state.seatedPitch &&
        base.sceneRevision == state.sceneRevision && base.currentProjectId == state.currentProjectId

    fun applyTo(state: SetState): SetState =
        if (camera == state.camera && origin == state.stageOrigin && seatedHeight == state.seatedHeight && seatedPitch == state.seatedPitch) state
        else state.copy(camera = camera, stageOrigin = origin, seatedHeight = seatedHeight, seatedPitch = seatedPitch)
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
    private data class SceneSnapshot(
        val props: List<Prop>, val selected: Int, val style: Style, val script: String, val fullSet: Boolean,
        val customStylePrompt: String, val castImagePath: String?, val anchorShotId: String?,
        val camera: Camera, val focal: Int, val aspectScope: Boolean, val builtInCastStyle: Style?,
        val anchorManuallyCleared: Boolean,
        val boardIds: List<String>?,
        val draftBoardId: String?,
        val projectId: String?,
    ) {
        fun restore(state: SetState) = state.copy(props = props, selected = selected, style = style, script = script,
            fullSet = fullSet, customStylePrompt = customStylePrompt, castImagePath = castImagePath, anchorShotId = anchorShotId,
            camera = camera, focal = focal, aspectScope = aspectScope, builtInCastStyle = builtInCastStyle,
            anchorManuallyCleared = anchorManuallyCleared,
            construction = null, adjustment = null, shot = null, activeMotionPlayback = null)
    }

    private fun SetState.sceneSnapshot(includeBoard: Boolean = false) = SceneSnapshot(props, selected, style, script, fullSet,
        customStylePrompt, castImagePath, anchorShotId,
        activeMotionPlayback?.returnCamera ?: camera, activeMotionPlayback?.returnFocal ?: focal,
        activeMotionPlayback?.returnAspectScope ?: aspectScope, builtInCastStyle, anchorManuallyCleared,
        if (includeBoard) board.map(Still::id) else null, draftBoardId, currentProjectId)

    private const val UNDO_LIMIT = 20
    private val historyLock = Any()
    private val undoStack = ArrayDeque<SceneSnapshot>()
    private val redoStack = ArrayDeque<SceneSnapshot>()
    private val activeGestures = mutableSetOf<Any>()
    private var gestureRecorded = false
    private val draftScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var projectsDir: File? = null
    private var draftJob: Job? = null
    private var draftDirty = false
    @Volatile private var studioFrame: StudioFrame? = null
    private val mutableStudioAxisWarning = MutableStateFlow(false)
    internal val studioAxisWarning = mutableStudioAxisWarning.asStateFlow()

    private fun liveFrame(state: SetState) = studioFrame?.takeIf { it.matches(state) }
    internal fun liveCamera(state: SetState = this.state.value) = liveFrame(state)?.camera ?: state.camera
    internal fun liveStudioOrigin(state: SetState) = liveFrame(state)?.origin ?: state.stageOrigin

    internal fun updateStudioAxisWarning() {
        val snapshot = state.value
        val crossing = snapshot.crossesActionAxisAt(liveCamera(snapshot))
        if (mutableStudioAxisWarning.value != crossing) mutableStudioAxisWarning.value = crossing
    }

    private fun SetState.withStudioFrame() = liveFrame(this)?.applyTo(this) ?: this

    internal fun commitStudioFraming(): SetState {
        if (liveFrame(state.value) != null) draftChange { it }
        return state.value
    }

    internal fun commitStudioWalk() {
        val snapshot = state.value
        val frame = liveFrame(snapshot) ?: return
        if (frame.origin != snapshot.stageOrigin || frame.seatedHeight != snapshot.seatedHeight ||
            frame.seatedPitch != snapshot.seatedPitch) commitStudioFraming()
    }

    internal fun beginGestureUndo(): Any = synchronized(historyLock) {
        commitStudioFraming()
        if (activeGestures.isEmpty()) gestureRecorded = false
        Any().also { activeGestures.add(it) }
    }

    internal fun isGestureUndoActive(gesture: Any?): Boolean = synchronized(historyLock) {
        gesture != null && gesture in activeGestures
    }

    internal fun commitGestureUndo(gesture: Any?) = synchronized(historyLock) {
        if (gesture != null) activeGestures.remove(gesture)
        Unit
    }

    private fun ArrayDeque<SceneSnapshot>.push(snapshot: SceneSnapshot) {
        if (size == UNDO_LIMIT) removeFirst()
        addLast(snapshot)
    }

    private fun SetState.historyFlags() = copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty())

    private fun sceneChange(gesture: Any? = null, change: (SetState) -> SetState) {
        synchronized(historyLock) { commitSceneChange(gesture, change) }
    }

    private fun commitSceneChange(gesture: Any?, change: (SetState) -> SetState) {
        if (gesture != null && gesture !in activeGestures) return
        while (true) {
            val base = mutable.value
            val current = if (gesture == null) base.withStudioFrame() else base
            val next = change(current)
            val changed = current.sceneSnapshot() != next.sceneSnapshot()
            val record = changed && (gesture == null || !gestureRecorded)
            val updated = if (record) next.copy(canUndo = true, canRedo = false) else next.historyFlags()
            if (!mutable.compareAndSet(base, updated)) continue
            if (changed || base.camera != current.camera) scheduleDraft()
            if (record) {
                undoStack.push(current.sceneSnapshot(includeBoard = current.sceneRevision != next.sceneRevision))
                redoStack.clear()
                if (gesture == null) activeGestures.clear() else gestureRecorded = true
            }
            return
        }
    }

    private fun restoreHistory(from: ArrayDeque<SceneSnapshot>, to: ArrayDeque<SceneSnapshot>) = synchronized(historyLock) {
        commitStudioFraming()
        activeGestures.clear()
        val snapshot = from.removeLastOrNull() ?: return@synchronized
        while (true) {
            val current = mutable.value
            var restored = snapshot.restore(current)
            val ids = snapshot.boardIds
            if (ids != null) {
                val shots = (current.board + current.archivedShots).associateBy(Still::id)
                val active = ids.mapNotNull(shots::get)
                val activeIds = ids.toHashSet()
                restored = restored.copy(
                    board = active,
                    archivedShots = shots.values.filterNot { it.id in activeIds },
                    draftBoardId = snapshot.draftBoardId, currentProjectId = snapshot.projectId,
                    shotArrivals = emptyMap(), recalledShotId = null, pendingStartKeyframe = null,
                    boardSlotOffset = active.minOfOrNull { it.number }?.minus(1) ?: shots.values.maxOfOrNull { it.number },
                    sceneRevision = current.sceneRevision + 1,
                )
            }
            val next = restored.copy(canUndo = undoStack.isNotEmpty() || to === undoStack,
                canRedo = redoStack.isNotEmpty() || to === redoStack)
            if (!mutable.compareAndSet(current, next)) continue
            to.push(current.sceneSnapshot(includeBoard = ids != null))
            scheduleDraft()
            break
        }
    }

    fun undo() = restoreHistory(undoStack, redoStack)
    fun redo() = restoreHistory(redoStack, undoStack)
    private val initialConfig = AiSettings(
        key = BuildConfig.DEFAULT_ARK_KEY,
        llmKey = BuildConfig.DEFAULT_LLM_KEY
    )
    private val mutable = MutableStateFlow(
        SetState(onlineReady = initialConfig.llmReady || initialConfig.mediaReady)
    )
    val state = mutable.asStateFlow()
    private val preview = MutableStateFlow<TablePreview?>(null)
    internal val tablePreview = preview.asStateFlow()
    internal fun showPreview(frame: TablePreview) {
        if (frame.appliesTo(state.value)) preview.value = frame
    }
    internal fun hidePreview(frame: TablePreview) { preview.compareAndSet(frame, null) }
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
    private val usbActive = MutableStateFlow(false)
    internal val headsetSession = usbActive.asStateFlow()

    internal fun connectHeadsetSession(value: AiSettings) {
        require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID == "com.lensstage.app.device")
        require(value.mediaProvider == MediaProvider.VERTEX_PROXY && value.mediaReady && value.llmKey.isNotBlank())
        configure(value)
        usbActive.value = true
    }

    fun configure(value: AiSettings) {
        val previous = config
        config = value
        mutable.update { it.copy(onlineReady = value.llmReady || value.mediaReady,
            trialQuota = it.trialQuota.takeIf { previous.mediaProvider == value.mediaProvider &&
                previous.activeTrialBase == value.activeTrialBase && previous.trialClientId == value.trialClientId }) }
    }

    internal fun requestOpenSettings() = mutable.update { it.copy(openSettingsSeq = it.openSettingsSeq + 1L) }
    internal fun updateTrialQuota(quota: TrialQuota?) = mutable.update { it.copy(trialQuota = quota) }
    @Synchronized
    internal fun refreshTrialQuotaAsync() {
        val settings = config
        quotaJob?.cancel()
        if (settings.mediaProvider != MediaProvider.TRIAL) return
        val base = settings.activeTrialBase ?: return
        quotaJob = draftScope.launch {
            val quota = TrialQuotaClient().fetch(base, settings.trialClientId)
            if (isActive && config === settings) updateTrialQuota(quota)
        }
    }
    private var quotaJob: Job? = null
    private const val MEDIA_PREFS = "media_connection"
    private const val SCENE_PREFS = "scene_projects"
    private val debugProxy = VertexProxySettings.fromDebugEnv(
        BuildConfig.DEFAULT_VERTEX_PROXY_URL, BuildConfig.DEFAULT_VERTEX_PROXY_ACCESS_TOKEN,
    )

    internal fun restoreMediaConnection(context: Context) {
        val prefs = context.getSharedPreferences(MEDIA_PREFS, Context.MODE_PRIVATE)
        val savedConfig = runCatching {
            AiSettings(base = prefs.getString("ark_base", initialConfig.base) ?: initialConfig.base,
                llmBase = prefs.getString("llm_base", initialConfig.llmBase) ?: initialConfig.llmBase,
                vision = prefs.getString("vision_model", initialConfig.vision) ?: initialConfig.vision,
                image = prefs.getString("ark_image_model", initialConfig.image) ?: initialConfig.image,
                video = prefs.getString("ark_video_model", initialConfig.video) ?: initialConfig.video,
                edits = prefs.getBoolean("ark_edits", initialConfig.edits))
        }.getOrDefault(initialConfig)
        fun secret(tag: String, target: String) = prefs.getString(tag, null)?.let {
            ProxyCredentialStore.openSecret(tag, "$tag:$target", it)
        }.orEmpty()
        val arkBase = if (initialConfig.key.isNotBlank()) initialConfig.base else savedConfig.base
        val llmBase = if (initialConfig.llmKey.isNotBlank()) initialConfig.llmBase else savedConfig.llmBase
        val trialClientId = TrialClientIdentity.getOrCreate(context)
        val trialBase = DEFAULT_TRIAL_BASE
        val defaults = initialConfig.vertex
        val providerName = BuildConfig.DEFAULT_MEDIA_PROVIDER.ifBlank { prefs.getString("provider", null).orEmpty() }
        val savedOrDefaultProvider = MediaProvider.entries.firstOrNull { it.name == providerName }
        val hasExplicitCredentials = initialConfig.key.isNotBlank() || initialConfig.llmKey.isNotBlank() ||
            BuildConfig.DEFAULT_VERTEX_ACCESS_TOKEN.isNotBlank() || BuildConfig.DEFAULT_VERTEX_PROXY_URL.isNotBlank()
        val provider = savedOrDefaultProvider ?: if (hasExplicitCredentials) initialConfig.mediaProvider else MediaProvider.TRIAL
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
                accessToken = BuildConfig.DEFAULT_VERTEX_ACCESS_TOKEN.ifBlank {
                    secret("vertex-oauth", BuildConfig.DEFAULT_VERTEX_PROJECT_ID.ifBlank { saved.project })
                },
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
        configure(AiSettings(arkBase, initialConfig.key.ifBlank { secret("ark-key", arkBase) },
            savedConfig.vision, savedConfig.image, savedConfig.edits, savedConfig.video,
            llmBase, initialConfig.llmKey.ifBlank { secret("llm-key", llmBase) }, provider, vertex, restoredProxy,
            trialBase = trialBase, trialClientId = trialClientId))
        refreshTrialQuotaAsync()
    }

    internal fun saveConnection(context: Context, value: AiSettings) {
        if (usbActive.value) {
            // Never persist temporary test keys, even if the user edits another preference.
            configure(value)
            return
        }
        val resolvedTrialBase = value.trialBase.ifBlank { config.trialBase.ifBlank { DEFAULT_TRIAL_BASE } }
        val resolvedClientId = value.trialClientId.ifBlank {
            config.trialClientId.ifBlank { TrialClientIdentity.getOrCreate(context) }
        }
        val persistedValue = if (value.trialBase == resolvedTrialBase && value.trialClientId == resolvedClientId) value
        else AiSettings(
            value.base, value.key, value.vision, value.image, value.edits, value.video,
            value.llmBase, value.llmKey, value.mediaProvider, value.vertex, value.vertexProxy,
            resolvedTrialBase, resolvedClientId,
        )
        val vertex = persistedValue.vertex
        val proxy = persistedValue.vertexProxy
        val prefs = context.getSharedPreferences(MEDIA_PREFS, Context.MODE_PRIVATE)
        fun secret(tag: String, target: String, token: String, default: String, previousTarget: String?): String? = when {
            token.isBlank() -> null
            token == default -> prefs.getString(tag, null).takeIf { target == previousTarget }
            else -> checkNotNull(ProxyCredentialStore.sealSecret(tag, "$tag:$target", token)) { "无法加密访问凭证" }
        }
        val proxyCredential = when {
            proxy.base.isBlank() || proxy.accessToken.isBlank() -> null
            proxy.base.trimEnd('/') == debugProxy.base && proxy.accessToken == debugProxy.accessToken ->
                prefs.getString("proxy_credential", null)
                    .takeIf { prefs.getString("proxy_url", "")?.trimEnd('/') == debugProxy.base }
            else -> ProxyCredentialStore.seal(proxy.base, proxy.accessToken)
        }
        prefs.edit()
            .putString("provider", persistedValue.mediaProvider.name)
            .putString("project", vertex.project)
            .putString("region", vertex.region)
            .putString("image_model", vertex.imageModel)
            .putString("video_model", vertex.videoModel)
            .putString("proxy_url", proxy.base)
            .putString("proxy_credential", proxyCredential)
            .putString("ark_base", persistedValue.base)
            .putString("llm_base", persistedValue.llmBase)
            .putString("vision_model", persistedValue.vision)
            .putString("ark_image_model", persistedValue.image)
            .putString("ark_video_model", persistedValue.video)
            .putBoolean("ark_edits", persistedValue.edits)
            .putString("ark-key", secret("ark-key", persistedValue.base, persistedValue.key, initialConfig.key, prefs.getString("ark_base", null)))
            .putString("llm-key", secret("llm-key", persistedValue.llmBase, persistedValue.llmKey, initialConfig.llmKey, prefs.getString("llm_base", null)))
            .putString("vertex-oauth", secret("vertex-oauth", vertex.project, vertex.accessToken,
                BuildConfig.DEFAULT_VERTEX_ACCESS_TOKEN, prefs.getString("project", null)))
            .apply()
        configure(persistedValue)
        refreshTrialQuotaAsync()
    }

    private fun scenePrefs(context: Context) = context.getSharedPreferences(SCENE_PREFS, Context.MODE_PRIVATE)

    internal fun restoreProjects(context: Context) {
        val prefs = scenePrefs(context)
        restoreProjects(context.filesDir, prefs.getString("current_project", null))
        mutable.update { it.copy(developerCodeMode = prefs.getBoolean("developer_code", false)) }
    }

    internal fun restoreProjects(filesDir: File, activeId: String?) = synchronized(historyLock) {
        stopDraft()
        projectsDir = filesDir
        val projects = SceneProjectStore(filesDir)
        val list = projects.list()
        val saved = activeId?.let { runCatching { projects.load(it) }.getOrNull() }
        val savedAt = list.firstOrNull { it.projectId == saved?.currentProjectId }?.updatedAtMs ?: Long.MIN_VALUE
        val restored = projects.loadDraft(newerThanMs = savedAt) ?: saved
        if (restored != null) useScene(restored)
        mutable.update { it.copy(projects = list) }
    }

    internal fun saveProject(context: Context, name: String) {
        val saved = saveProject(context.filesDir, name)
        scenePrefs(context).edit().putString("current_project", saved.projectId).apply()
    }

    internal fun saveProject(filesDir: File, name: String): SceneProjectInfo = synchronized(historyLock) {
        commitStudioFraming()
        val projects = SceneProjectStore(filesDir)
        val saved = projects.save(state.value, name)
        val draftId = state.value.draftBoardId
        val board = state.value.board.map { frame ->
            if (frame.projectId != null && frame.projectId != draftId) frame
            else frame.copy(projectId = saved.projectId).also(FilmProduction::save)
        }
        val list = projects.list()
        mutable.update { it.copy(projects = list, currentProjectId = saved.projectId, draftBoardId = null, board = board) }
        clearDraft(filesDir, projects)
        saved
    }

    internal fun loadProject(context: Context, id: String) {
        loadProject(context.filesDir, id)
        scenePrefs(context).edit().putString("current_project", id).apply()
    }

    internal fun loadProject(filesDir: File, id: String) = synchronized(historyLock) {
        val projects = SceneProjectStore(filesDir)
        val saved = checkNotNull(projects.load(id)) { "场次不存在" }
        clearDraft(filesDir, projects)
        useScene(saved)
    }

    internal fun newProject(context: Context) {
        newProject(context.filesDir)
        scenePrefs(context).edit().remove("current_project").apply()
    }

    internal fun newProject(filesDir: File) = synchronized(historyLock) {
        clearDraft(filesDir, SceneProjectStore(filesDir))
        useScene(SetState())
    }

    private fun clearDraft(filesDir: File, projects: SceneProjectStore) {
        projects.clearDraft()
        stopDraft()
        projectsDir = filesDir
    }

    private fun stopDraft() {
        draftJob?.cancel()
        draftJob = null
        draftDirty = false
    }

    private fun scheduleDraft() {
        if (projectsDir == null) return
        draftDirty = true
        draftJob?.cancel()
        draftJob = draftScope.launch {
            delay(1200)
            synchronized(historyLock) { if (isActive) savePendingDraft() }
        }
    }

    private fun draftChange(change: (SetState) -> SetState) = synchronized(historyLock) {
        val previous = mutable.getAndUpdate { change(it.withStudioFrame()) }
        if (projectsDir != null && previous.sceneSnapshot() != state.value.sceneSnapshot()) scheduleDraft()
    }

    fun flushDraft() = synchronized(historyLock) {
        commitStudioFraming()
        draftJob?.cancel()
        savePendingDraft()
    }

    private fun savePendingDraft() {
        val dir = projectsDir ?: return
        if (!draftDirty) return
        runCatching { SceneProjectStore(dir).saveDraft(state.value) }
            .onSuccess { draftDirty = false }
            .onFailure { Log.w("LensStageProjects", "Could not save scene draft", it) }
    }

    internal fun setProjectsDirForTest(dir: File?) = synchronized(historyLock) {
        stopDraft()
        projectsDir = dir
    }

    internal fun deleteProject(context: Context, id: String) {
        val projects = SceneProjectStore(context.filesDir)
        projects.trash(id)
        val list = projects.list()
        if (state.value.currentProjectId == id) scenePrefs(context).edit().remove("current_project").apply()
        mutable.update { it.copy(projects = list, currentProjectId = it.currentProjectId.takeUnless { current -> current == id }) }
    }

    private fun useScene(scene: SetState) = synchronized(historyLock) {
        studioFrame = null
        undoStack.clear()
        redoStack.clear()
        activeGestures.clear()
        mutable.update { current ->
            val shots = (current.board + current.archivedShots).distinctBy { it.id }
            val activeId = scene.currentProjectId ?: scene.draftBoardId
            val (board, archived) = shots.partition { activeId != null && it.projectId == activeId }
            val anchor = scene.anchorShotId?.takeIf { id -> shots.any { it.id == id } }
            scene.sceneSnapshot().restore(current).copy(
                currentProjectId = scene.currentProjectId,
                draftBoardId = scene.draftBoardId,
                board = board, archivedShots = archived, shotArrivals = emptyMap(),
                boardSlotOffset = board.minOfOrNull { it.number }?.minus(1) ?: shots.maxOfOrNull { it.number } ?: 0,
                sceneRevision = current.sceneRevision + 1,
                anchorShotId = anchor,
                recalledShotId = null,
                pendingStartKeyframe = null,
            ).historyFlags()
        }
    }

    internal fun setDeveloperCodeMode(context: Context, enabled: Boolean) {
        scenePrefs(context).edit().putBoolean("developer_code", enabled).apply()
        mutable.update { it.copy(developerCodeMode = enabled) }
    }

    fun style(value: Style) = sceneChange { it.copy(style = value) }
    fun setCastImage(path: String?) = sceneChange { it.copy(castImagePath = path) }
    internal fun selectBuiltInCast(style: Style) = sceneChange { it.copy(builtInCastStyle = style, castImagePath = null) }
    fun setCustomStylePrompt(text: String, gesture: Any? = null) = sceneChange(gesture) { it.copy(customStylePrompt = text) }

    internal fun requestOpenHistory() = mutable.update { it.copy(openHistorySeq = it.openHistorySeq + 1L) }
    fun setAnchorShot(shotId: String?) = sceneChange {
        it.copy(anchorShotId = shotId, anchorManuallyCleared = shotId == null)
    }
    fun setAutoRenderStill(enabled: Boolean) = mutable.update { it.copy(autoRenderStill = enabled) }
    fun toggleAutoRenderStill() = draftChange { it.copy(autoRenderStill = !it.autoRenderStill) }
    internal fun restoreShotHistory(shots: List<Still>) = synchronized(historyLock) {
        mutable.update { s -> s.copy(archivedShots = shots, boardSlotOffset = shots.maxOfOrNull { it.number } ?: 0) }
    }

    fun publish(frame: Still) = synchronized(historyLock) {
        val before = mutable.getAndUpdate { it.withShot(frame) }
        if (before.anchorShotId != state.value.anchorShotId) scheduleDraft()
    }

    internal fun publishExposure(frame: Still, sceneRevision: Long) = synchronized(historyLock) {
        val current = state.value
        val sameScene = current.sceneRevision == sceneRevision
        val draftId = if (sameScene && current.currentProjectId == null) {
            current.draftBoardId ?: "draft-${UUID.randomUUID()}"
        } else current.draftBoardId
        val scoped = if (sameScene) frame.copy(projectId = current.currentProjectId ?: draftId) else frame
        FilmProduction.save(scoped)
        mutable.update {
            if (sameScene || (scoped.projectId != null && scoped.projectId == (it.currentProjectId ?: it.draftBoardId)))
                it.copy(draftBoardId = draftId).withShot(scoped)
            else it.copy(archivedShots = it.archivedShots + scoped)
        }
        if (current.draftBoardId != draftId || current.anchorShotId != state.value.anchorShotId) scheduleDraft()
    }

    private fun SetState.withShot(frame: Still): SetState {
        if (archivedShots.any { it.id == frame.id }) {
            return copy(archivedShots = archivedShots.map { if (it.id == frame.id) frame else it })
        }
        val old = board.firstOrNull { it.id == frame.id }
        val arrived = old?.image == null && frame.image != null
        return copy(
            board = if (old == null) board + frame else board.map { if (it.id == frame.id) frame else it },
            anchorShotId = anchorShotId ?: frame.id.takeIf {
                !anchorManuallyCleared && old?.image != frame.image && frame.generatedReferencePath() != null
            },
            shotArrivals = if (arrived) shotArrivals + (boardSlot(frame.number) to ShotArrival(frame.id, System.nanoTime()))
                else shotArrivals
        )
    }

    internal fun updateExistingShot(id: String, persist: Boolean = true, change: (Still) -> Still): Boolean =
        synchronized(historyLock) {
            val current = mutable.value.findShot(id) ?: return@synchronized false
            val updated = change(current)
            if (current != updated) {
                if (persist) FilmProduction.save(updated)
                val before = mutable.getAndUpdate { it.withShot(updated) }
                if (before.anchorShotId != state.value.anchorShotId) scheduleDraft()
            }
            true
        }

    fun toggleStar(id: String) {
        updateExistingShot(id) { it.copy(starred = !it.starred) }
    }

    fun updateShotActionPrompt(id: String, actionPrompt: String) {
        updateExistingShot(id) { it.copy(actionPrompt = actionPrompt) }
    }

    fun jumpToShotCamera(frame: Still) {
        draftChange {
            it.copy(camera = frame.camera, focal = frame.focal, aspectScope = frame.aspectScope, shot = null,
                recalledShotId = frame.id, activeMotionPlayback = null)
        }
    }

    fun reorderShot(id: String, delta: Int) = synchronized(historyLock) {
        val snapshot = mutable.value
        val index = snapshot.board.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized
        val target = (index.toLong() + delta).coerceIn(0, snapshot.board.lastIndex.toLong()).toInt()
        if (index == target) return@synchronized
        val ordered = snapshot.board.toMutableList()
        ordered.add(target, ordered.removeAt(index))
        FilmProduction.saveShotOrder(snapshot.archivedShots + ordered)
        mutable.update { it.copy(board = ordered) }
    }

    fun deleteShot(id: String, ctx: Context? = null) = synchronized(historyLock) {
        val frame = mutable.value.findShot(id) ?: return@synchronized
        FilmProduction.deleteShotFiles(ctx, frame)
        mutable.update { current ->
            val snapshot = if (current.activeMotionPlayback?.shotId == id) current.stopPlayback(restoreCamera = true) else current
            snapshot.copy(
                board = snapshot.board.filterNot { it.id == id },
                archivedShots = snapshot.archivedShots.filterNot { it.id == id },
                anchorShotId = snapshot.anchorShotId.takeUnless { it == id },
                recalledShotId = snapshot.recalledShotId.takeUnless { it == id },
                shotArrivals = snapshot.shotArrivals.filterValues { it.id != id }
            )
        }
        for (stack in listOf(undoStack, redoStack)) {
            for (index in stack.indices) {
                val snapshot = stack[index]
                if (snapshot.anchorShotId == id) stack[index] = snapshot.copy(anchorShotId = null)
            }
        }
        FilmProduction.clearVideoWork(id)
    }
    internal fun pickInspiration(style: Style, expected: SetState? = null): Boolean {
        val scene = OfflineFilmSets.build(style)
        val title = OfflineFilmSets.title(style)
        if (expected != null) return replaceSceneIfUnchanged(expected, scene.props, title, scene.style, scene.camera)
        applyBlueprint(scene.props, title, scene.style, scene.camera)
        return true
    }

    fun applyBlueprint(props: List<Prop>, script: String, style: Style? = null, setup: CameraSetup? = null,
                       animate: Boolean = true) = sceneChange { s ->
        val base = if (s.hasScene && s.board.isNotEmpty()) {
            s.copy(board = emptyList(), archivedShots = (s.board + s.archivedShots).distinctBy(Still::id),
                currentProjectId = null, draftBoardId = null, shotArrivals = emptyMap(), recalledShotId = null,
                boardSlotOffset = (s.board + s.archivedShots).maxOfOrNull { it.number })
        } else s
        val next = s.numberBlueprint(props)
        val camera = setup ?: CameraPreset.WIDE.setup(next)
        base.copy(props = next, tablePick = TablePick.ALL, fineDrag = false,
            selected = (next.firstOrNull { it.buildRole == BuildRole.HERO } ?: next.firstOrNull())?.id ?: NO_SELECTION,
            script = script, style = style ?: s.style, fullSet = true,
            camera = camera.camera, focal = camera.focal, shot = null, adjustment = null, activeMotionPlayback = null,
            pendingStartKeyframe = null, anchorShotId = null, anchorManuallyCleared = false, sceneRevision = s.sceneRevision + 1)
            .let { updated ->
                if (next.isEmpty() || !animate) updated.copy(construction = null)
                else updated.startConstruction(next.mapTo(mutableSetOf()) { it.id }, fullSet = true)
            }
    }

    internal fun replaceSceneIfUnchanged(expected: SetState, props: List<Prop>, script: String, style: Style,
                                         setup: CameraSetup?, displayed: TablePreview? = null): Boolean =
        synchronized(historyLock) {
            val current = state.value
            if (!current.canReplace(expected)) return@synchronized false
            val alreadyShown = displayed != null && preview.value === displayed && displayed.finished &&
                displayed.baseline === expected && displayed.plan.props == props
            applyBlueprint(props, script, style, setup, animate = !alreadyShown)
            true
        }

    internal fun applyScenePatch(expected: SetState, patch: ScenePatch, refined: Pair<Int, Model.CodeMesh>? = null): Boolean = synchronized(historyLock) {
        val baseline = mutable.value
        if (baseline.props !== expected.props || baseline.style != expected.style || baseline.sceneRevision != expected.sceneRevision) return@synchronized false
        val ids = baseline.props.mapTo(mutableSetOf(), Prop::id)
        check(ids.containsAll(patch.removals) && patch.updates.all { it.id in ids && it.id !in patch.removals }) {
            "微调目标不存在或与移除指令冲突，请重试"
        }
        commitSceneChange(null) { current ->
            val revision = refined?.takeIf { (id, model) -> current.props.any { it.id == id && it.model != model } }
            if (patch.refineHero != null || refined != null) {
                check(revision != null && revision.first == patch.refinementTarget(current.props)?.id && revision.first !in patch.removals) {
                    "主体未修改，已保留原片场，请重试"
                }
            }
            val next = patch.apply(current.props, revision)
            check(!current.hasScene || next.any { it.lamp == null }) { "请至少保留一件布景" }
            check(next.size == current.props.count { it.id !in patch.removals } + patch.additions.size) {
                "片场已满，请减少新增物件"
            }
            check(next != current.props || (patch.style != null && patch.style != current.style)) { "没有可应用的变化，请重新描述" }
            checkLocalPlacement(current.props, next)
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
            updated
        }
        true
    }

    fun finishSceneAdjustment(expected: SceneAdjustment? = null) = mutable.update {
        if (expected != null && it.adjustment !== expected) it else it.copy(adjustment = null)
    }

    fun lens(mm: Int) {
        require(mm in cinemaFocals)
        draftChange { it.copy(focal = mm) }
    }

    fun setTablePick(mode: TablePick) = mutable.update { it.copy(tablePick = mode) }
    internal fun alignTable(alignment: TableAlignment?) = mutable.update {
        if (it.space == Space.TABLE && tablePreview.value == null) it.copy(tableAlignment = alignment) else it
    }
    fun cycleTableView() = mutable.update { it.copy(tableView = it.tableView.next()) }
    fun recenterTable() = mutable.update {
        if (it.space == Space.TABLE && tablePreview.value == null) {
            it.copy(tableView = TableView.STANDARD, tableAlignment = null, recenterSeq = it.recenterSeq + 1)
        } else it
    }
    fun positionMonitor(across: Int, lift: Int) = mutable.update {
        it.copy(monitorAcross = across.coerceIn(-2, 4), monitorLift = lift.coerceIn(-3, 3),
            finderMode = FinderMode.MONITOR)
    }
    fun swapMonitor() = mutable.update { it.copy(monitorRight = !it.monitorRight, finderMode = FinderMode.MONITOR) }
    fun toggleFineDrag() = mutable.update { it.copy(fineDrag = !it.fineDrag) }

    fun select(id: Int) = draftChange { s ->
        if (s.selected != id && (id == NO_SELECTION || s.props.any { it.id == id })) s.copy(selected = id) else s
    }
    fun edit(id: Int, gesture: Any? = null, change: (Prop) -> Prop) = editProp(id, gesture, change)

    private fun editProp(id: Int, gesture: Any? = null, change: (Prop) -> Prop?) = sceneChange(gesture) { s ->
        val original = s.props.firstOrNull { it.id == id } ?: return@sceneChange s
        val updated = change(original) ?: return@sceneChange s
        s.copy(props = s.props.map { if (it.id == id) updated else it }, selected = id, adjustment = null)
    }

    fun changeActorPose(id: Int, asset: Asset) {
        require(asset.family == Family.ACTOR)
        editProp(id) { prop -> prop.takeIf { it.actorAsset != null }?.copy(model = Model.Stock(asset)) }
    }

    fun renameActor(id: Int, name: String, gesture: Any? = null) = editProp(id, gesture) { prop ->
        prop.takeIf { it.actorAsset != null }?.copy(actorName = name.trim().ifEmpty { null })
    }

    fun aimLightAt(lampId: Int, target: V3) = editProp(lampId) { prop ->
        prop.aimedLight(target).takeUnless { it == prop }
    }

    fun applyLightingPreset(preset: LightingPreset) = sceneChange { s ->
        val scene = s.props.filterNot { it.lamp != null || (it.model as? Model.Stock)?.asset?.family == Family.LIGHT }
        val rig = preset.rig(s.nextPropId(), lightingSubjectCenter(scene))
        s.copy(props = scene + rig, selected = rig.first().id, construction = null, adjustment = null)
    }

    internal fun dragProp(id: Int, delta: V3, gesture: Any? = null) = edit(id, gesture) { moveStageProp(it, delta) }
    fun scaleBy(id: Int, factor: Float, gesture: Any? = null) {
        if (!factor.isFinite() || factor <= 0f) return
        edit(id, gesture) {
            if (it.lamp != null) it else it.copy(scale = SliderMath.clampScale(it.scale * factor))
        }
    }
    fun rotateYawBy(id: Int, deltaDegrees: Float, gesture: Any? = null) {
        if (!deltaDegrees.isFinite()) return
        edit(id, gesture) {
            it.copy(rotation = it.rotation.copy(y = SliderMath.normalizeYaw(it.rotation.y + deltaDegrees)))
        }
    }
    fun add(asset: Asset) = append { id -> stock(id, asset, V3(.24f, if (asset.family == Family.LIGHT) 2f else 0f, .65f)) }
    fun add(model: Model.Blueprint) = append { id -> Prop(id, model, V3(-1.32f,0f,.42f)) }
    fun add(model: Model.CodeMesh) = sceneChange { s ->
        val position = freePropPosition(model, s.props)
            ?: throw IllegalStateException("当前片场没有足够空位放置「${model.title}」")
        val prop = Prop(s.nextPropId(), model, position)
        check(insideStageDeck(prop)) { "道具超出片场，请缩小尺寸" }
        s.copy(props = s.props + prop, selected = prop.id).startConstruction(setOf(prop.id))
    }
    internal fun replaceSelectedModel(expected: SetState, model: Model.CodeMesh): Boolean = synchronized(historyLock) {
        val current = state.value
        if (current.sceneRevision != expected.sceneRevision || current.props !== expected.props ||
            current.selected != expected.selected || current.subject?.model !is Model.CodeMesh) return@synchronized false
        replaceModel(current.selected, model)
        true
    }
    fun replaceModel(id: Int, model: Model.CodeMesh) = sceneChange { s ->
        val original = s.props.firstOrNull { it.id == id } ?: return@sceneChange s
        if (original.model == model) return@sceneChange s
        val next = s.props.map { if (it.id == id) it.copy(model = model) else it }
        checkLocalPlacement(s.props, next)
        s.copy(props = next, selected = id)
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

    private fun append(make: (Int) -> Prop) = sceneChange { s ->
        val prop = make(s.nextPropId())
        s.copy(props = s.props + prop, selected = prop.id)
    }
    fun stage(entered: Boolean) {
        draftChange { s ->
            s.copy(space = if (entered) Space.STUDIO else Space.TABLE, progress = 0f, shot = null,
                construction = null, adjustment = null, mrPipVisible = !entered && s.mrPipVisible,
                framingMode = if (entered) FramingMode.FOLLOW else FramingMode.LOCKED,
                seatedHeight = 0f, seatedPitch = 0f, pendingStartKeyframe = null, activeMotionPlayback = null,
                stageOrigin = if (entered) StageOrigin.at(s.camera) else null)
        }
        studioFrame = null
        mutableStudioAxisWarning.value = false
    }
    internal fun markStudioReady(ready: Boolean) {
        draftChange {
            it.copy(progress = if (ready) 1f else 0f,
                framingMode = if (ready) it.framingMode else FramingMode.LOCKED,
                pendingStartKeyframe = it.pendingStartKeyframe.takeIf { ready })
        }
        if (!ready) studioFrame = null
    }
    internal fun followBody() = draftChange {
        it.copy(framingMode = FramingMode.FOLLOW, seatedHeight = 0f, seatedPitch = 0f,
            shot = null, activeMotionPlayback = null)
    }
    internal fun applyTrackedFraming(head: Camera?): Camera {
        val snapshot = state.value
        if (snapshot.space != Space.STUDIO || snapshot.progress != 1f || snapshot.framingMode != FramingMode.FOLLOW) {
            return snapshot.camera
        }
        val frame = liveFrame(snapshot) ?: StudioFrame(snapshot)
        val camera = head ?: frame.camera
        if (!camera.differsFrom(frame.camera, .002f, .12f)) return frame.camera
        studioFrame = frame.copy(camera = camera)
        return camera
    }
    internal fun walkStudio(right: Float, up: Float, forward: Float, turn: Float, pitch: Float) {
        val snapshot = state.value
        if (snapshot.space != Space.STUDIO || snapshot.progress != 1f) return
        val frame = liveFrame(snapshot) ?: StudioFrame(snapshot)
        val origin = frame.origin ?: return
        // The room origin has its own yaw. Walking follows the wearer's current horizontal gaze.
        val heading = if (snapshot.framingMode == FramingMode.FOLLOW) frame.camera.yaw else origin.yaw
        val next = origin.walk(right, forward, turn, up, heading)
        studioFrame = if (snapshot.framingMode != FramingMode.FOLLOW) frame.copy(origin = next) else {
            val move = V3(next.x - origin.x, next.y - origin.y, next.z - origin.z)
            val optical = frame.camera.copy(position = frame.camera.position + move, yaw = frame.camera.yaw + turn)
            frame.copy(origin = next, camera = optical.bounded(180f), seatedHeight = 0f, seatedPitch = 0f)
        }
    }
    fun move(right: Float, up: Float, forward: Float) = draftChange {
        it.copy(camera = it.camera.translate(right,up,forward).bounded(), framingMode = FramingMode.LOCKED,
            shot = null, activeMotionPlayback = null)
    }
    internal fun dragMrCamera(delta: V3) = draftChange {
        it.copy(camera = moveCameraFromMrTable(it.camera, delta), shot = null, activeMotionPlayback = null)
    }
    fun look(yaw: Float, pitch: Float) = draftChange {
        it.copy(camera = it.camera.copy(yaw = it.camera.yaw+yaw, pitch = (it.camera.pitch+pitch).coerceIn(-80f,80f)),
            framingMode = FramingMode.LOCKED, shot = null, activeMotionPlayback = null)
    }
    fun setCameraRoll(roll: Float) {
        if (roll.isFinite()) draftChange {
            it.copy(camera = it.camera.copy(roll = roll.coerceIn(-30f, 30f)), framingMode = FramingMode.LOCKED,
                shot = null, activeMotionPlayback = null)
        }
    }
    fun startShot(shot: Shot) {
        shotStart = commitStudioFraming().camera
        shotTime = 0f
        mutable.update { it.copy(shot = shot, framingMode = FramingMode.LOCKED, activeMotionPlayback = null) }
    }
    fun advanceShot(dt: Float) {
        val shot = state.value.shot ?: return
        shotTime = (shotTime + dt / 2.4f).coerceAtMost(1f)
        draftChange { it.copy(camera = shotPose(shot, shotStart, shotTime).bounded(), shot = shot.takeIf { shotTime < 1f }) }
    }
    fun cameraPreset(preset: CameraPreset) = draftChange {
        val setup = preset.setup(it.props)
        it.copy(camera = setup.camera, focal = it.pendingStartKeyframe?.focal ?: setup.focal, shot = null,
            framingMode = FramingMode.LOCKED, activeMotionPlayback = null)
    }
    fun resetCamera() = draftChange {
        it.copy(camera = if (it.fullSet) CameraPreset.WIDE.setup(it.props).camera else Camera(), shot = null,
            framingMode = FramingMode.LOCKED, seatedHeight = 0f, seatedPitch = 0f,
            activeMotionPlayback = null)
    }

    fun startMotionPlayback(shot: Still) {
        val samples = shot.motion?.samples?.takeIf { it.size >= 2 } ?: return
        val duration = samples.last().timeMs.toFloat() - samples.first().timeMs.toFloat()
        if (duration <= 0f) return
        commitStudioFraming()
        mutable.update { state ->
            val original = state.stopPlayback(restoreCamera = true)
            val playback = MotionPlayback(shot.id, samples, duration, returnCamera = original.camera,
                returnFocal = original.focal, returnAspectScope = original.aspectScope)
            original.copy(activeMotionPlayback = playback, camera = samples.first().camera,
                focal = shot.focal, aspectScope = shot.aspectScope, shot = null, framingMode = FramingMode.LOCKED,
                recalledShotId = shot.id,
                mrPipVisible = original.mrPipVisible || original.space == Space.TABLE && original.hasScene,
                finderMode = if (original.space == Space.STUDIO && !original.viewfinderVisible) FinderMode.MONITOR else original.finderMode)
        }
    }

    fun advanceMotionPlayback(dtSec: Float) {
        if (!dtSec.isFinite() || dtSec <= 0f) return
        mutable.update { state ->
            val playback = state.activeMotionPlayback ?: return@update state
            val elapsed = playback.elapsedMs + dtSec * 1000f
            if (elapsed > playback.durationMs && playback.elapsedMs == playback.durationMs) {
                state.stopPlayback(restoreCamera = true)
            } else {
                val progress = elapsed.coerceAtMost(playback.durationMs)
                state.copy(camera = interpolateMotionCamera(playback.samples, progress + playback.samples.first().timeMs),
                    activeMotionPlayback = playback.copy(elapsedMs = progress))
            }
        }
    }

    fun stopMotionPlayback(restoreCamera: Boolean = true) = mutable.update { it.stopPlayback(restoreCamera) }

    private fun SetState.stopPlayback(restoreCamera: Boolean): SetState {
        val playback = activeMotionPlayback ?: return this
        if (!restoreCamera) return copy(activeMotionPlayback = null)
        return copy(activeMotionPlayback = null, camera = playback.returnCamera, focal = playback.returnFocal,
            aspectScope = playback.returnAspectScope)
    }
    fun triggerFlash() = mutable.update { it.copy(flashSeq = it.flashSeq + 1L, construction = null, adjustment = null) }
    fun setMotionDuration(sec: Int) {
        if (sec == 3 || sec == 5) draftChange { it.copy(motionDurationSec = sec) }
    }
    internal fun stageBlockingStart(keyframe: BlockingKeyframe, projectId: String?): Boolean {
        val old = mutable.getAndUpdate {
            if (it.space == Space.STUDIO && it.progress == 1f && it.currentProjectId == projectId &&
                it.pendingStartKeyframe == null) {
                it.copy(pendingStartKeyframe = keyframe, focal = keyframe.focal, aspectScope = keyframe.aspectScope)
            } else it
        }
        return old.space == Space.STUDIO && old.progress == 1f && old.currentProjectId == projectId &&
            old.pendingStartKeyframe == null
    }
    internal fun clearBlockingStart(expected: BlockingKeyframe? = null): Boolean {
        val old = mutable.getAndUpdate {
            if (expected == null || it.pendingStartKeyframe === expected) it.copy(pendingStartKeyframe = null) else it
        }
        return old.pendingStartKeyframe != null && (expected == null || old.pendingStartKeyframe === expected)
    }
    fun setRecording(active: Boolean, elapsedMs: Long = 0L, count: Int = 0) = mutable.update {
        it.copy(recording = active, recordingElapsedMs = elapsedMs, recordingCount = count)
    }
    fun toggleViewfinder() = setViewfinderVisible(!state.value.viewfinderVisible)
    fun changeFinder(mode: FinderMode) = mutable.update { it.copy(finderMode = mode) }
    fun toggleMrPip() = mutable.update {
        if (it.hasScene && it.space == Space.TABLE) it.copy(mrPipVisible = !it.mrPipVisible) else it
    }
    internal fun setMrPipVisible(visible: Boolean) = mutable.update {
        it.copy(mrPipVisible = visible && it.hasScene && it.space == Space.TABLE)
    }
    internal fun hideMrPip() = mutable.update { it.copy(mrPipVisible = false) }
    fun toggleAxisGuide() = mutable.update { it.copy(axisGuideVisible = !it.axisGuideVisible) }
    fun setViewfinderVisible(visible: Boolean) = changeFinder(if (visible) FinderMode.MONITOR else FinderMode.CLEAN)
    fun toggleAspectScope() = draftChange { it.copy(aspectScope = !it.aspectScope) }
    fun setAspectScope(scope: Boolean) = draftChange { it.copy(aspectScope = scope) }
    fun deleteSelected() = sceneChange { s ->
        val index = s.props.indexOfFirst { it.id == s.selected }
        if (index < 0) return@sceneChange s
        val next = s.props.filterNot { it.id == s.selected }
        val remainingBuild = s.construction?.ids.orEmpty() - s.selected
        s.copy(
            props = next,
            selected = next.getOrNull(minOf(index, next.lastIndex))?.id ?: NO_SELECTION,
            construction = s.construction?.takeIf { remainingBuild.isNotEmpty() }?.copy(ids = remainingBuild),
            adjustment = null
        )
    }
    fun clearSet() = sceneChange {
        it.copy(props = emptyList(), selected = NO_SELECTION, fullSet = true, script = "",
            camera = Camera(), focal = 24, shot = null, construction = null, adjustment = null, activeMotionPlayback = null)
    }

    fun resetSet() = sceneChange { s ->
        s.copy(props = openingSet, selected = 2, fullSet = false, script = Style.RAIN.example, camera = Camera(), focal = 24,
            shot = null, construction = null, adjustment = null, activeMotionPlayback = null)
    }
}
