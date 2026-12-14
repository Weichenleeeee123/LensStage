package com.lensstage.app.domain

internal enum class WalkStride(val label: String, val metres: Float, val turn: Float) {
    FINE("10 cm", .1f, 5f), NORMAL("50 cm", .5f, 15f), FAR("1 m", 1f, 30f);
    fun next() = entries[(ordinal + 1) % entries.size]
}

internal data class WalkStep(val right: Float = 0f, val up: Float = 0f, val forward: Float = 0f, val turn: Float = 0f)

internal enum class WalkButton(val title: String) {
    TURN_LEFT("↶ 左转"), FORWARD("↑ 前进"), TURN_RIGHT("↷ 右转"),
    LEFT("← 左移"), STRIDE("步幅"), RIGHT("右移 →"),
    DOWN("降低"), BACK("↓ 后退"), UP("升高");

    fun step(stride: WalkStride): WalkStep? = when (this) {
        TURN_LEFT -> WalkStep(turn = stride.turn)
        TURN_RIGHT -> WalkStep(turn = -stride.turn)
        FORWARD -> WalkStep(forward = stride.metres)
        BACK -> WalkStep(forward = -stride.metres)
        LEFT -> WalkStep(right = -stride.metres)
        RIGHT -> WalkStep(right = stride.metres)
        DOWN -> WalkStep(up = -stride.metres.coerceAtMost(.5f))
        UP -> WalkStep(up = stride.metres.coerceAtMost(.5f))
        STRIDE -> null
    }
}
