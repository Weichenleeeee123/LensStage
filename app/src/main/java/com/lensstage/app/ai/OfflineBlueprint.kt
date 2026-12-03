package com.lensstage.app.ai

import android.content.res.AssetManager
import com.lensstage.app.render.ProceduralBlueprint

fun loadSteps(assets: AssetManager) = assets.open("blueprints/steps.json").bufferedReader().use {
    ProceduralBlueprint.decode(it.readText())
}

fun presetStairs() = ProceduralBlueprint.decode(
    """{"name":"阶梯台","root":{"type":"stairs","steps":4,"size":[1.4,0.72,1.2],"shade":0.78}}"""
)

fun presetNeonSign() = ProceduralBlueprint.decode(
    """{"name":"霓虹牌","root":{"type":"neon_sign","size":[0.92,0.52,0.14],"color":[0.22,0.85,0.96],"emissive":0.90}}"""
)

fun presetRailing() = ProceduralBlueprint.decode(
    """{"name":"天台护栏","root":{"type":"railing","posts":5,"size":[2.1,1.0,0.08],"shade":0.62}}"""
)

fun presetBooth() = ProceduralBlueprint.decode(
    """{"name":"港风卡座","root":{"type":"booth","size":[1.65,1.05,1.55],"color":[0.58,0.24,0.22],"shade":0.78}}"""
)
