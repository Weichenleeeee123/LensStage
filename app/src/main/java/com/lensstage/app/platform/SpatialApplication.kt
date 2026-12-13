package com.lensstage.app.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.lensstage.app.mainApp

open class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.lensstage.app.state.LensStageStore.restoreMediaConnection(this)
        com.lensstage.app.state.FilmProduction.restore(this)
        com.lensstage.app.state.LensStageStore.restoreProjects(this)
        launch(::mainApp)
    }
}
