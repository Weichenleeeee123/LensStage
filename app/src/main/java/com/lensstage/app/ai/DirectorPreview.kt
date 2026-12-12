package com.lensstage.app.ai

import com.lensstage.app.domain.CameraSetup
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.Style

/** One immutable table snapshot. A preview is never a saved project or a storyboard entry. */
internal data class DirectorPreview(
    val props: List<Prop>,
    val style: Style,
    val camera: CameraSetup,
    val label: String,
    val growingIds: Set<Int>,
    val risks: List<String> = emptyList()
)
