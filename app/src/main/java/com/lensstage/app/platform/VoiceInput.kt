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
import com.lensstage.app.domain.VoiceStateMachine
import com.lensstage.app.domain.VoiceStatus
import com.lensstage.app.domain.VoiceUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Encapsulates Android SpeechRecognizer (`zh-CN`, partial results) + runtime permission handling
 * with safe fallback when system speech service is absent (e.g., emulator or headless XR builds).
 */
internal class VoiceInputController(
    private val context: Context,
    private val onFinalTranscript: (String) -> Unit
) {
    private val appCtx = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val machine = VoiceStateMachine()
    private val mutableState = MutableStateFlow(machine.state)
    val state: StateFlow<VoiceUiState> = mutableState.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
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

    fun isServiceAvailable(): Boolean = runCatching {
        SpeechRecognizer.isRecognitionAvailable(appCtx)
    }.getOrDefault(false)

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun toggle() {
        val current = machine.state.status
        if (current == VoiceStatus.LISTENING || current == VoiceStatus.PROCESSING) {
            stop()
            return
        }
        start()
    }

    fun start() {
        val available = isServiceAvailable()
        val permitted = hasAudioPermission()
        mutableState.value = machine.onStartRequested(serviceAvailable = available, hasPermission = permitted)
        when (machine.state.status) {
            VoiceStatus.UNAVAILABLE -> {
                Log.i("LensStageVoice", "Speech recognition unavailable on this device; falling back to text input")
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
        mainHandler.post {
            runCatching { recognizer?.stopListening() }
            mutableState.value = machine.onStopRequested()
        }
    }

    fun dispose() {
        runCatching { permissionLauncher?.unregister() }
        mainHandler.post {
            runCatching {
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
        }
    }

    private fun startListeningOnMain() {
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
                Log.w("LensStageVoice", "Failed to start SpeechRecognizer", err)
                mutableState.value = machine.onError(-1)
            }
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            mutableState.value = machine.onReadyForSpeech()
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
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
