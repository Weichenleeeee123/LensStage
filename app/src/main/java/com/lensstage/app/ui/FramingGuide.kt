package com.lensstage.app.ui

import com.lensstage.app.domain.FramingMode

internal val FramingMode.framingLabel: String
    get() = when (this) {
        FramingMode.FOLLOW -> "跟身取景"
        FramingMode.LOCKED -> "定格"
    }

internal fun FramingMode.framingHint(): String = when (this) {
    FramingMode.FOLLOW -> "转头取景，左摇杆移动，左柄 Y/X 或右摇杆上下升降"
    FramingMode.LOCKED -> "机位已定格，点「恢复跟身」继续跟头取景"
}
