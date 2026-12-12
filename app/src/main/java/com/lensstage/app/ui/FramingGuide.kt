package com.lensstage.app.ui

import com.lensstage.app.domain.FramingMode

internal val FramingMode.framingLabel: String
    get() = when (this) {
        FramingMode.FOLLOW -> "跟身取景"
        FramingMode.HANDHELD -> "手持取景"
        FramingMode.LOCKED -> "定格"
    }

internal fun FramingMode.framingHint(handheldShot: Boolean): String? = when (this) {
    FramingMode.FOLLOW -> "走动取景，握住右手侧键掌镜"
    FramingMode.HANDHELD -> if (handheldShot) "松开侧键，定格机位" else "举手构图，扣扳机拍摄"
    FramingMode.LOCKED -> if (handheldShot) null else "再握侧键掌镜"
}
