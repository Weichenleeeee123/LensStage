package com.lensstage.app.ai

import com.lensstage.app.domain.*
import kotlin.math.abs

internal data class HeroRequest(
    val title: String,
    val brief: String,
    val position: V3,
    val yaw: Float = 0f,
    val maxWidth: Float = 4.2f,
    val maxDepth: Float = 4.2f
)

internal fun heroPreset(type: StageShellType): CodePreset = when (type) {
    StageShellType.COURTYARD -> CodeCadClient.PRESETS[1]
    StageShellType.STREET -> CodeCadClient.PRESETS[3]
    StageShellType.TERRACE -> portalPreset("山城石券门", ".69,.48,.29", ".43,.25,.18")
    StageShellType.INTERIOR -> portalPreset("大厅主拱", ".38,.27,.22", ".54,.32,.19")
    StageShellType.PLAZA -> portalPreset("剧场纪念拱", ".64,.61,.51", ".35,.34,.28")
}

private fun portalPreset(title: String, stone: String, trim: String) = CodePreset(
    title, title, "建造带石阶、完整石拱券与冠饰的$title",
    """let span = 2.55; let h = 2.45; let d = .62
       stack {
         material($stone); box(span+.18,.17,d+.62)
         material($stone); arch(span,h,d,.38)
         material($trim); box(span+.14,.18,d+.12)
         material($stone); gable_roof(span+.12,.42,d+.15,.05)
       }
    """.trimIndent()
)

internal fun arrangeDressing(
    planned: List<Prop>,
    architecture: List<Prop>,
    fillDefaults: Boolean = true,
    preferredAnchors: Map<Int, V3> = emptyMap(),
    underTargets: Map<Int, Int> = emptyMap(),
    room: V3? = null,
): List<Prop> {
    val placed = mutableListOf<Prop>()
    val occupied = architecture.flatMap { prop -> propCollisionBounds(prop).map { prop.id to it } }.toMutableList()
    val dirs = listOf(
        1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f,
        .7071f to .7071f, .7071f to -.7071f, -.7071f to .7071f, -.7071f to -.7071f,
    )
    fun place(prop: Prop) {
        val initial = propBounds(prop)
        val anchor = preferredAnchors[prop.id]
        val underId = underTargets[prop.id]
        val cover = underId?.let { id ->
            architecture.firstOrNull { it.id == id }?.let(::SightProp)
                ?: throw CustomMeshUnavailable("找不到${prop.label}上方的结构")
        }
        val relevant = occupied.map { it.second }
        val candidates = buildList {
            add(V3())
            // Probe relative to the actual roof, even if the planned pose was far away.
            if (cover != null) {
                val b = cover.bounds
                for (i in -6..6) for (j in -6..6) {
                    add(V3(b.center.x + i * (b.max.x - b.min.x) / 14f - initial.center.x, 0f,
                        b.center.z + j * (b.max.z - b.min.z) / 14f - initial.center.z))
                }
            }
            for (step in 1..16) {
                val d = step * .15f
                for ((ux, uz) in dirs) add(V3(ux * d, 0f, uz * d))
            }
        }.sortedBy { shift ->
            val distShift = kotlin.math.hypot(shift.x, shift.z)
            if (anchor == null) distShift else {
                val c = initial.center + shift
                distShift + 2f * kotlin.math.hypot(c.x - anchor.x, c.z - anchor.z)
            }
        }
        for (shift in candidates) {
            val position = prop.position + shift
            val box = initial.translated(shift)
            if (position.x !in -6f..6f || position.z !in -6.5f..4.5f) continue
            val floor = relevant.filter { it.max.y in 0f.. .22f && it.overlaps(box) }.maxOfOrNull { it.max.y } ?: 0f
            val lift = (floor - box.min.y).coerceAtLeast(0f)
            val finalBox = box.translated(V3(y = lift))
            if (room != null && (finalBox.min.x < -room.x / 2 || finalBox.max.x > room.x / 2 ||
                finalBox.min.z < studioDeck.center.z - room.z / 2 || finalBox.max.z > studioDeck.center.z + room.z / 2 ||
                finalBox.max.y > room.y)) continue
            if (relevant.any { it.max.y > finalBox.min.y + .025f && it.overlaps(finalBox, .07f) }) continue
            if (cover != null && !cover.covers(finalBox)) continue
            val placedProp = prop.copy(position = position + V3(y = lift))
            if (insideStageDeck(placedProp)) {
                placed += placedProp
                occupied += prop.id to finalBox
                return
            }
        }
        if (cover != null) throw CustomMeshUnavailable("「${prop.label}」在「${cover.prop.label}」下方没有足够净空")
    }
    fun actors() = placed.count { (it.model as? Model.Stock)?.asset?.family == Family.ACTOR }
    for (item in planned) {
        val count = placed.size
        place(item)
        if (placed.size == count) throw CustomMeshUnavailable("「${item.label}」碰撞或越界，找不到空位")
    }
    if (!fillDefaults) return placed
    if (actors() < 2) place(stock(0, Asset.STANDOFF, V3(-1.43f, 0f, 1.32f), -33f))
    if (actors() < 2) place(stock(0, Asset.GLANCE, V3(1.32f, 0f, .90f), 148f))
    if (placed.none { (it.model as? Model.Stock)?.asset?.family != Family.ACTOR }) {
        place(stock(0, Asset.STREETLAMP, V3(-3.1f, 0f, 3.5f), 0f))
    }
    return placed
}

internal fun stageLighting(
    planned: List<Prop>,
    style: Style,
    target: V3,
    room: V3? = null,
    windows: List<Prop> = emptyList(),
): List<Prop> {
    val lights = planned.filter { it.lamp?.intensity?.let { power -> power > 0f } == true }
        .filter { abs(it.position.x) <= 6f && it.position.z in -6.5f..4.5f && it.position.y in 2.5f..5.5f }
        .distinctBy { it.position }.take(3)
    if (lights.size != planned.size) throw CustomMeshUnavailable("灯光越界、位置重复或超过三盏")
    fun fitRoom(pos: V3): V3 {
        val r = room ?: return pos
        val minX = (-r.x * .5f + .45f).coerceAtMost(0f)
        val maxX = (r.x * .5f - .45f).coerceAtLeast(0f)
        val minZ = (studioDeck.center.z - r.z * .5f + .45f).coerceAtMost(studioDeck.center.z)
        val maxZ = (studioDeck.center.z + r.z * .5f + .6f).coerceIn(minZ, studioDeck.center.z + 4.5f)
        val maxY = (r.y - .35f).coerceAtLeast(2.1f)
        return V3(pos.x.coerceIn(minX, maxX), pos.y.coerceIn(2.1f, maxY.coerceAtLeast(2.1f)), pos.z.coerceIn(minZ, maxZ))
    }
    val winFixture = windows.firstOrNull()?.let { win ->
        val wb = propBounds(win)
        val rad = Math.toRadians(win.rotation.y.toDouble()).toFloat()
        val inwardX = kotlin.math.sin(rad)
        val inwardZ = kotlin.math.cos(rad)
        val keyPos = V3(
            (wb.center.x - inwardX * .75f).coerceIn(-6f, 6f),
            ((wb.max.y + .25f).coerceIn(2.4f, 5.2f)),
            (wb.center.z - inwardZ * .75f).coerceIn(-6.5f, 4.5f),
        )
        val baseLamp = OfflineFilmSets.lighting(style).first()
        val aim = Camera.aimed(keyPos, target)
        baseLamp.copy(position = keyPos, rotation = V3(aim.pitch, aim.yaw))
    }
    val defaults = (listOfNotNull(winFixture) + OfflineFilmSets.lighting(style).map { fixture ->
        val p = fitRoom(fixture.position)
        val aim = Camera.aimed(p, target)
        fixture.copy(position = p, rotation = V3(aim.pitch, aim.yaw))
    }).filter { fixture -> lights.none { it.position == fixture.position } }
    return lights + defaults.take(3 - lights.size)
}
