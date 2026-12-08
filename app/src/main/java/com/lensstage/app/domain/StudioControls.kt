package com.lensstage.app.domain

import kotlin.math.abs
import kotlin.math.roundToInt

/** Maps a 3D two-handed spatial rotation delta into horizontal turntable yaw degrees. */
fun gestureYawDelta(degree: Float, axisY: Float, axisZ: Float): Float {
    if (!degree.isFinite() || !axisY.isFinite() || !axisZ.isFinite()) return 0f
    return if (abs(axisY) >= abs(axisZ)) degree * axisY else -degree * axisZ
}

/** Continuous slider range & step mapping utilities for MR spatial controls. */
object SliderMath {
    fun valueToFraction(value: Float, min: Float, max: Float): Float {
        if (max <= min) return 0f
        return ((value - min) / (max - min)).coerceIn(0f, 1f)
    }

    fun fractionToValue(fraction: Float, min: Float, max: Float, step: Float = 0f): Float {
        if (max <= min) return min
        val clamped = fraction.coerceIn(0f, 1f)
        val raw = min + clamped * (max - min)
        if (step <= 0f) return raw.coerceIn(min, max)
        val snapped = min + ((raw - min) / step).roundToInt() * step
        return snapped.coerceIn(min, max)
    }

    /** Wraps arbitrary Euler yaw angle smoothly into [-180, 180]. */
    fun normalizeYaw(deg: Float): Float {
        var angle = deg % 360f
        if (angle > 180f) angle -= 360f
        if (angle < -180f) angle += 360f
        return angle
    }

    fun clampScale(scale: Float): Float = scale.coerceIn(0.3f, 2.5f)

    fun clampHeight(y: Float, isLamp: Boolean): Float = y.coerceIn(0f, if (isLamp) 3.6f else 2.2f)

    fun clampIntensity(lm: Float): Float = lm.coerceIn(0f, 25000f)

    fun clampPitch(deg: Float): Float = deg.coerceIn(-80f, 0f)
}

enum class VoiceStatus {
    IDLE,
    REQUESTING_PERMISSION,
    LISTENING,
    PROCESSING,
    UNAVAILABLE,
    ERROR
}

data class VoiceUiState(
    val status: VoiceStatus = VoiceStatus.IDLE,
    val partialText: String = "",
    val finalText: String = "",
    val message: String = "",
    val audioLevel: Float = 0f,
)

/** Pure Kotlin state machine driving speech-recognition states & graceful fallback messages. */
class VoiceStateMachine(initial: VoiceUiState = VoiceUiState()) {
    var state: VoiceUiState = initial
        private set

    fun onStartRequested(serviceAvailable: Boolean, hasPermission: Boolean): VoiceUiState {
        if (!serviceAvailable) {
            state = VoiceUiState(
                status = VoiceStatus.UNAVAILABLE,
                message = UNAVAILABLE_MESSAGE
            )
            return state
        }
        if (!hasPermission) {
            state = VoiceUiState(
                status = VoiceStatus.REQUESTING_PERMISSION,
                message = "正在请求麦克风权限…"
            )
            return state
        }
        state = VoiceUiState(
            status = VoiceStatus.LISTENING,
            message = "请说出导演指令…"
        )
        return state
    }

    fun onPermissionResult(granted: Boolean, serviceAvailable: Boolean): VoiceUiState {
        if (!granted) {
            state = VoiceUiState(
                status = VoiceStatus.UNAVAILABLE,
                message = "未授麦克风权限，请直接输入或点击再试"
            )
            return state
        }
        return onStartRequested(serviceAvailable = serviceAvailable, hasPermission = true)
    }

    fun onReadyForSpeech(): VoiceUiState {
        state = state.copy(status = VoiceStatus.LISTENING, message = "正在聆听…")
        return state
    }

    fun onPartialResult(text: String): VoiceUiState {
        val clean = text.trim()
        state = state.copy(
            status = VoiceStatus.LISTENING,
            partialText = clean,
            message = if (clean.isNotEmpty()) "识别中：$clean" else "正在聆听…"
        )
        return state
    }

    fun onListeningProgress(message: String, audioLevel: Float = 0f): VoiceUiState {
        state = state.copy(status = VoiceStatus.LISTENING, message = message,
            audioLevel = if (audioLevel.isNaN()) 0f else audioLevel.coerceIn(0f, 1f))
        return state
    }

    fun onProcessing(message: String = "正在转写语音…"): VoiceUiState {
        state = state.copy(status = VoiceStatus.PROCESSING, message = message, audioLevel = 0f)
        return state
    }

    fun onStopRequested(): VoiceUiState {
        state = if (state.partialText.isNotBlank()) {
            state.copy(status = VoiceStatus.PROCESSING, message = "正在完成转写…", audioLevel = 0f)
        } else {
            VoiceUiState(status = VoiceStatus.IDLE)
        }
        return state
    }

    fun onFinalResult(text: String): VoiceUiState {
        val clean = text.trim()
        state = if (clean.isNotEmpty()) {
            VoiceUiState(
                status = VoiceStatus.IDLE,
                finalText = clean,
                message = "已识别：$clean"
            )
        } else {
            VoiceUiState(
                status = VoiceStatus.ERROR,
                message = "未识别到清晰语音，请再试或直接输入"
            )
        }
        return state
    }

    fun onErrorMessage(message: String): VoiceUiState {
        state = VoiceUiState(status = VoiceStatus.ERROR, message = message)
        return state
    }

    fun onError(errorCode: Int): VoiceUiState {
        val msg = when (errorCode) {
            ERROR_AUDIO -> "麦克风采集异常，请直接输入或真机使用"
            ERROR_INSUFFICIENT_PERMISSIONS -> "缺少录音权限，请直接输入"
            ERROR_NO_MATCH, ERROR_SPEECH_TIMEOUT -> "未听到清晰指令，请再试一次"
            ERROR_RECOGNIZER_BUSY -> "语音服务繁忙，请稍后再试"
            ERROR_NETWORK, ERROR_NETWORK_TIMEOUT -> "语音识别网络超时，请检查连接或直接输入"
            else -> UNAVAILABLE_MESSAGE
        }
        state = VoiceUiState(status = VoiceStatus.ERROR, message = msg)
        return state
    }

    fun reset(): VoiceUiState {
        state = VoiceUiState()
        return state
    }

    companion object {
        const val UNAVAILABLE_MESSAGE = "当前设备未启用系统语音识别，请直接输入或真机使用"
        const val ERROR_NETWORK_TIMEOUT = 1
        const val ERROR_NETWORK = 2
        const val ERROR_AUDIO = 3
        const val ERROR_SPEECH_TIMEOUT = 6
        const val ERROR_NO_MATCH = 7
        const val ERROR_RECOGNIZER_BUSY = 8
        const val ERROR_INSUFFICIENT_PERMISSIONS = 9
    }
}
