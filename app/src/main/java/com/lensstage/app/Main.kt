package com.lensstage.app

import androidx.compose.ui.unit.dp
import com.lensstage.app.content.HomeStage
import com.lensstage.app.ui.DirectorPanel
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.*

const val TABLE_ID = "LensTable"
const val DESK_ID = "DirectorDesk"
const val STUDIO_ID = "FilmStudio"
fun boardId(slot: Int) = "StoryboardPanel$slot"

fun mainApp(scope: SpatialAppScope) = with(scope) {
    DefaultWindowContainer { PicoTheme { HomeStage(studio = false) } }
    WindowContainer(id = DESK_ID, form = Form.Planar,
        defaultSize = WindowContainerSize(width = 740.dp, height = 560.dp),
        enableMaterialBackground = true,
        placement = { containers.firstOrNull { it.id == TABLE_ID }?.let { Placement.left(it, 12.dp) } ?: Placement.none() }
    ) { PicoTheme { DirectorPanel() } }
    Stage(id = STUDIO_ID) { PicoTheme { HomeStage(studio = true) } }
    repeat(3) { slot ->
        WindowContainer(id=boardId(slot),form=Form.Planar,
            defaultSize=WindowContainerSize(width=760.dp,height=540.dp),enableMaterialBackground=false,
            placement={
                val previous = containers.firstOrNull { it.id == boardId(slot - 1) }
                if (previous != null) Placement.right(previous, 12.dp)
                else containers.firstOrNull { it.id == TABLE_ID }
                    ?.let { Placement.right(it, 205.dp) } ?: Placement.none()
            }
        ) { PicoTheme { com.lensstage.app.ui.StoryboardPanel(slot) } }
    }
}
