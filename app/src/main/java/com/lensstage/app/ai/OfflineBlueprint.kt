package com.lensstage.app.ai

import android.content.res.AssetManager
import com.lensstage.app.render.ProceduralBlueprint

fun loadSteps(assets: AssetManager) = assets.open("blueprints/steps.json").bufferedReader().use {
    ProceduralBlueprint.decode(it.readText())
}
