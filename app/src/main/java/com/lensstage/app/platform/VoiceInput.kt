package com.lensstage.app.platform

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.lensstage.app.ai.SpeechTranscribeClient
import com.lensstage.app.ai.SpeechTranscribeException
import com.lensstage.app.domain.VoiceStateMachine
import com.lensstage.app.domain.VoiceStatus
import com.lensstage.app.domain.VoiceUiState
import com.lensstage.app.state.LensStageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Hybrid voice input controller: uses Android [SpeechRecognizer] when the system ROM provides a
 * RecognitionService, and falls back smoothly to in-app [PcmAudioRecorder] + [SpeechTranscribeClient]
 * when system speech services are absent (e.g., standalone PICO OS 6 CN or emulator builds).
 */
internal class VoiceInputController(
    private val context: Context,
    private val onFinalTranscript: (String) -> Unit
) {
    private val appCtx = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val machine = VoiceStateMachine()
    private val mutableState = MutableStateFlow(machine.state)
    val state: StateFlow<VoiceUiState> = mutableState.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var activeRecorder: PcmAudioRecorder? = null
    private var cloudJob: Job? = null

    private val permissionLauncher: ActivityResultLauncher<String>? = findActivity(context)
        ?.activityResultRegistry
        ?.register(
            "lensstage-voice-record-${System.identityHashCode(this)}",
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            val avail = isServiceAvailable()
            mutableState.value = machine.onPermissionResult(granted = granted, serviceAvailable = avail)
            if (granted && avail && machine.state.status == VoiceStatus.LISTENING) {
                startListeningOnMain()
            }
        }

    fun isSystemRecognitionAvailable(): Boolean = runCatching {
        SpeechRecognizer.isRecognitionAvailable(appCtx)
    }.getOrDefault(false)

    fun isServiceAvailable(): Boolean =
        isSystemRecognitionAvailable() || LensStageStore.config.canTranscribeCloud

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun toggle() {
        val current = machine.state.status
        if (current == VoiceStatus.LISTENING) {
            stop()
            return
        }
        if (current == VoiceStatus.PROCESSING) return
        start()
    }

    fun start() {
        val available = isServiceAvailable()
        val permitted = hasAudioPermission()
        mutableState.value = machine.onStartRequested(serviceAvailable = available, hasPermission = permitted)
        when (machine.state.status) {
            VoiceStatus.UNAVAILABLE -> {
                Log.i("LensStageVoice", "Speech recognition unavailable; falling back to text/keyboard input")
            }
            VoiceStatus.REQUESTING_PERMISSION -> {
                val launcher = permissionLauncher
                if (launcher != null) {
                    runCatching { launcher.launch(Manifest.permission.RECORD_AUDIO) }
                        .onFailure {
                            Log.w("LensStageVoice", "Permission launcher failed", it)
                            mutableState.value = machine.onPermissionResult(granted = false, serviceAvailable = available)
                        }
                } else {
                    mutableState.value = machine.onPermissionResult(granted = false, serviceAvailable = available)
                }
            }
            VoiceStatus.LISTENING -> startListeningOnMain()
            else -> Unit
        }
    }

    fun stop() {
        val recorder = activeRecorder
        if (recorder != null) {
            recorder.requestStop()
            mutableState.value = machine.onProcessing("正在转写语音…")
            return
        }
        mainHandler.post {
            runCatching { recognizer?.stopListening() }
            mutableState.value = machine.onStopRequested()
        }
    }

    fun dispose() {
        runCatching { permissionLauncher?.unregister() }
        activeRecorder?.requestStop()
        cloudJob?.cancel()
        cloudJob = null
        activeRecorder = null
        scope.cancel()
        mainHandler.post {
            runCatching {
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
        }
    }

    private fun startListeningOnMain() {
        if (isSystemRecognitionAvailable()) {
            mainHandler.post {
                runCatching {
                    if (recognizer == null) {
                        recognizer = SpeechRecognizer.createSpeechRecognizer(appCtx).apply {
                            setRecognitionListener(listener)
                        }
                    }
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    }
                    recognizer?.startListening(intent)
                }.onFailure { err ->
                    Log.w("LensStageVoice", "Failed to start system SpeechRecognizer", err)
                    if (LensStageStore.config.canTranscribeCloud) startCloudRecording()
                    else mutableState.value = machine.onError(-1)
                }
            }
        } else {
            startCloudRecording()
        }
    }

    private fun startCloudRecording() {
        if (cloudJob?.isActive == true) return
        val recorder = PcmAudioRecorder()
        activeRecorder = recorder
        val listening = "正在聆听 · 说完自动识别"
        mutableState.value = machine.onListeningProgress(listening)
        cloudJob = scope.launch {
            try {
                val wav = recorder.record { _, level ->
                    mainHandler.post {
                        if (machine.state.status == VoiceStatus.LISTENING) {
                            mutableState.value = machine.onListeningProgress(listening, level)
                        }
                    }
                }
                activeRecorder = null
                if (wav.size <= 44 + 3200) {
                    mutableState.value = machine.onErrorMessage("未听到清晰指令，请再试一次")
                    return@launch
                }
                mutableState.value = machine.onProcessing("正在转写语音…")
                val transcript = SpeechTranscribeClient().transcribe(wav, LensStageStore.config)
                mutableState.value = machine.onFinalResult(transcript)
                if (machine.state.finalText.isNotEmpty()) {
                    onFinalTranscript(machine.state.finalText)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpeechTranscribeException) {
                mutableState.value = machine.onErrorMessage(e.message ?: "语音转写失败，请直接输入")
            } catch (e: Exception) {
                Log.w("LensStageVoice", "Cloud audio capture failed", e)
                mutableState.value = machine.onErrorMessage("麦克风不可用，请点击输入框使用键盘语音")
            } finally {
                activeRecorder = null
                LensStageStore.refreshTrialQuotaAsync()
            }
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            mutableState.value = machine.onReadyForSpeech()
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) {
            if (machine.state.status == VoiceStatus.LISTENING) {
                mutableState.value = machine.onListeningProgress(machine.state.message, (rmsdB + 2f) / 12f)
            }
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            mutableState.value = machine.onStopRequested()
        }

        override fun onError(error: Int) {
            Log.w("LensStageVoice", "SpeechRecognizer error=$error")
            mutableState.value = machine.onError(error)
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            mutableState.value = machine.onFinalResult(text)
            if (machine.state.finalText.isNotEmpty()) {
                onFinalTranscript(machine.state.finalText)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotEmpty()) {
                mutableState.value = machine.onPartialResult(text)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun findActivity(ctx: Context): ComponentActivity? =
        generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ComponentActivity>()
            .firstOrNull()
}

@Composable
internal fun rememberVoiceInputController(onFinalTranscript: (String) -> Unit): VoiceInputController {
    val ctx = LocalContext.current
    val callbackState = rememberUpdatedState(onFinalTranscript)
    val controller = remember(ctx) {
        VoiceInputController(ctx) { text -> callbackState.value(text) }
    }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }
    return controller
}
