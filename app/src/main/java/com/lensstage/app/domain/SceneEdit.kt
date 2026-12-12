package com.lensstage.app.domain

internal sealed interface SceneIntent {
    data object Rebuild : SceneIntent
    data object AskOnline : SceneIntent
    data class Patch(val value: ScenePatch) : SceneIntent
}

internal fun resolveSceneCommand(intent: SceneIntent, allowReplacement: Boolean): SceneIntent? =
    if (!allowReplacement && intent == SceneIntent.Rebuild) null else intent

class SceneAdjustment(val before: Map<Int, Prop>)

internal data class PropUpdate(
    val id: Int, val delta: V3 = V3(), val scaleMultiplier: Float = 1f, val deltaYaw: Float = 0f
)

internal data class ScenePatch(
    val style: Style? = null,
    val lightScale: Float = 1f,
    val lightGel: Gel? = null,
    val updates: List<PropUpdate> = emptyList(),
    val removals: Set<Int> = emptySet(),
    val additions: List<Prop> = emptyList(),
    val refineHero: String? = null,
    val summary: String = "已微调片场",
    val refineId: Int? = null
) {
    fun refinementTarget(props: List<Prop>): Prop? =
        if (refineId == null) sceneHero(props)
        else props.singleOrNull { it.id == refineId && it.model is Model.CodeMesh }

    fun apply(props: List<Prop>, replacement: Pair<Int, Model.CodeMesh>? = null): List<Prop> {
        val byId = updates.groupBy(PropUpdate::id)
        val existing = props.mapNotNull { original ->
            if (original.id in removals) return@mapNotNull null
            var prop = if (replacement?.first == original.id) original.copy(model = replacement.second) else original
            for (change in byId[original.id].orEmpty()) {
                prop = boundStageProp(prop.copy(
                    position = prop.position + change.delta,
                    rotation = prop.rotation.copy(y = SliderMath.normalizeYaw(prop.rotation.y + change.deltaYaw)),
                    scale = (prop.scale * change.scaleMultiplier).coerceIn(.05f, 3f)
                ))
            }
            val lamp = prop.lamp
            if (lamp != null && (lightGel != null || lightScale != 1f)) {
                prop = prop.copy(lamp = lamp.copy(gel = lightGel ?: lamp.gel,
                    temperature = lamp.temperature.takeIf { lightGel == null },
                    intensity = (lamp.intensity * lightScale).coerceIn(0f, 30000f)))
            }
            prop
        }
        val nextId = (props.maxOfOrNull { it.id } ?: 0) + 1
        val available = (36 - existing.size).coerceAtLeast(0)
        val next = existing + additions.take(available).mapIndexed { index, item ->
            boundStageProp(item.copy(id = nextId + index))
        }
        return next
    }
}

internal fun sceneHero(props: List<Prop>): Prop? =
    props.firstOrNull { it.buildRole == BuildRole.HERO && it.model is Model.CodeMesh }
        ?: props.firstOrNull { it.buildRole != BuildRole.SHELL && it.model is Model.CodeMesh }

internal object SceneEdit {
    private val explicitRebuild = Regex(
        "重新布景|整场重建|从头搭建|(?:重建|重新生成|清空)(?:整套|整个)?(?:片场|场景|布景)|" +
        "(?:换|建|造|做|生成|搭建)(?:个|一套|一条|一座|一个|一间|一片).*(?:片场|场景|街巷|长街|咖啡巷|街区|庭院|剧场|广场|大厅|酒馆)"
    )
    private val requestChange = Regex("把|给.+(?:加|装|换)|挪|调|删|移|改成|改为|切换|换成|换个|换|换为|放大|缩小|转|提高|降低|去掉|保留|微调|再加|多加|加高|加装|增添|补|往")
    private val architecturalDetail = Regex("灯笼|一层|一圈|飞檐|瓦片|窗棂|屋顶|宝顶|立柱|牌匾|柱头")
    private val clauseBreak = Regex("[，,；;。！!、]+|并且|同时|然后|并")
    private val lightWords = Regex("灯光|主光|补光|暖光|冷光|轮廓光|灯(?!笼)")
    private val meters = Regex("""(\d+(?:\.\d+)?)\s*(?:米|m)""", RegexOption.IGNORE_CASE)
    private val degrees = Regex("""(\d+(?:\.\d+)?)\s*(?:度|°)""")

    fun intent(text: String, props: List<Prop>, selected: Int): SceneIntent {
        val clean = text.trim()
        if (props.isEmpty() || explicitRebuild.containsMatchIn(clean)) return SceneIntent.Rebuild
        val clauses = clean.split(clauseBreak).map(String::trim).filter(String::isNotEmpty)
        val patches = clauses.map { local(it, props, selected) }
        if (patches.isNotEmpty() && patches.all { it != null }) {
            val edits = patches.filterNotNull()
            return SceneIntent.Patch(ScenePatch(
                style = edits.lastOrNull { it.style != null }?.style,
                lightScale = edits.fold(1f) { current, edit -> current * edit.lightScale }.coerceIn(.1f, 4f),
                lightGel = edits.lastOrNull { it.lightGel != null }?.lightGel,
                updates = edits.flatMap { it.updates },
                removals = edits.flatMap { it.removals }.toSet(),
                additions = edits.flatMap { it.additions },
                summary = "已微调片场 · " + edits.joinToString("并") { it.summary }
            ))
        }
        return if (patches.any { it != null } || requestChange.containsMatchIn(clean)) SceneIntent.AskOnline
        else SceneIntent.Rebuild
    }

    private fun local(text: String, props: List<Prop>, selected: Int): ScenePatch? {
        if (architecturalDetail.containsMatchIn(text) && Regex("加|换|改|删|更").containsMatchIn(text)) return null
        val requestedStyle = when {
            Regex("雨夜|雨景").containsMatchIn(text) -> Style.RAIN
            Regex("赛博|霓虹").containsMatchIn(text) -> Style.NEON
            Regex("暖阳|落日|夕阳|黄金时刻").containsMatchIn(text) -> Style.SUN
            else -> null
        }
        if (requestedStyle != null && Regex("换|改|切|调成").containsMatchIn(text) &&
            !lightWords.containsMatchIn(text) && !Regex("长街|庭院|咖啡巷|片场|街区").containsMatchIn(text)
        ) return ScenePatch(style = requestedStyle, summary = "切换${requestedStyle.label}风格")

        val gel = when {
            Regex("冷蓝|青蓝|冷光|偏冷").containsMatchIn(text) -> Gel.COOL
            Regex("暖光|暖色|暖阳色|暖黄|琥珀|偏暖").containsMatchIn(text) -> Gel.WARM
            Regex("柔白|白光|中性光").containsMatchIn(text) -> Gel.WHITE
            else -> null
        }
        if (Regex("加一盏|补一盏|加暖光").containsMatchIn(text) && gel != null) {
            val asset = when (gel) { Gel.WARM -> Asset.AMBER; Gel.COOL -> Asset.CYAN; Gel.WHITE -> Asset.SOFT }
            val x = if (props.count { it.lamp != null && it.position.x < 0f } <= props.count { it.lamp != null && it.position.x > 0f }) -3.1f else 3.1f
            val p = V3(x, 4.1f, 2.9f)
            val aim = Camera.aimed(p, V3(0f, 1.3f, -1.8f))
            return ScenePatch(additions = listOf(stock(0, asset, p).copy(rotation = V3(aim.pitch, aim.yaw))),
                summary = "补${gel.label}灯光")
        }
        val dim = Regex("调暗|变暗|暗一点|灯光暗|压暗|压低亮度|调低").containsMatchIn(text)
        val brighten = Regex("调亮|变亮|亮一点|提亮|调高亮度").containsMatchIn(text)
        if ((lightWords.containsMatchIn(text) && (dim || brighten || gel != null)) ||
            (gel != null && Regex("换|改|调").containsMatchIn(text))
        ) {
            if (props.none { it.lamp != null }) return null
            val intensity = when { dim -> .75f; brighten -> 1.25f; else -> 1f }
            val labels = listOfNotNull(if (dim) "调暗灯光" else if (brighten) "调亮灯光" else null,
                gel?.let { "换${it.label}灯光" })
            return ScenePatch(lightScale = intensity, lightGel = gel, summary = labels.joinToString("并"))
        }

        val actors = Regex("演员|人偶|人物").containsMatchIn(text)
        val hero = sceneHero(props)
        val explicitHero = Regex("主(?:体|建筑)|古亭|亭子").containsMatchIn(text)
        val byName = props.filter {
            val streetLamp = (it.model as? Model.Stock)?.asset == Asset.STREETLAMP
            (it.label.length >= 2 && text.contains(it.label)) ||
                (streetLamp && (text.contains("路灯") || text.contains("街灯")))
        }.maxByOrNull { it.label.length }
        val subjects = when {
            actors -> props.filter { (it.model as? Model.Stock)?.asset?.family == Family.ACTOR }
            explicitHero -> listOfNotNull(hero)
            byName != null -> listOf(byName)
            else -> listOfNotNull(hero ?: props.firstOrNull { it.id == selected && it.buildRole != BuildRole.SHELL })
        }
        if (subjects.isEmpty()) return null
        if (Regex("删掉|去掉|移除|删除").containsMatchIn(text)) {
            if (!actors && !explicitHero && byName == null) return null
            return ScenePatch(removals = subjects.map(Prop::id).toSet(), summary = "移除${if (actors) "演员" else subjects.first().label}")
        }
        val distance = meters.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.coerceIn(.05f, 3f) ?: .55f
        val movement = when {
            Regex("后移|往后|向后|后挪").containsMatchIn(text) -> V3(z = -distance)
            Regex("前移|往前|向前|前挪").containsMatchIn(text) -> V3(z = distance)
            Regex("左移|往左|向左|左挪").containsMatchIn(text) && !text.contains("转") -> V3(x = -distance)
            Regex("右移|往右|向右|右挪").containsMatchIn(text) && !text.contains("转") -> V3(x = distance)
            else -> V3()
        }
        val grow = Regex("放大|变大|大一点").containsMatchIn(text)
        val shrink = Regex("缩小|变小|小一点").containsMatchIn(text)
        val rotate = Regex("转一下|旋转|转动|顺时针|向[左右]转|往[左右]转|转\\d").containsMatchIn(text)
        val yaw = if (rotate) {
            val angle = degrees.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.coerceIn(1f, 180f) ?: 15f
            if (Regex("逆时针|左转").containsMatchIn(text)) -angle else angle
        } else 0f
        val center = actors && Regex("中间|中线|靠拢").containsMatchIn(text)
        if (movement == V3() && !grow && !shrink && !rotate && !center) return null
        val mul = if (grow) 1.15f else if (shrink) .85f else 1f
        val updates = subjects.map {
            val translation = if (center) V3(x = -it.position.x.coerceIn(-distance, distance)) else movement
            PropUpdate(it.id, translation, mul, yaw)
        }
        val who = if (actors) "演员" else if (explicitHero || byName == null) "主体" else subjects.first().label
        val labels = listOfNotNull(
            if (center) "${who}靠向中间" else when {
                movement.z < 0f -> "后移$who"
                movement.z > 0f -> "前移$who"
                movement.x < 0f -> "左移$who"
                movement.x > 0f -> "右移$who"
                else -> null
            },
            if (grow) "放大$who" else if (shrink) "缩小$who" else null,
            if (rotate) "旋转$who" else null
        )
        return ScenePatch(updates = updates, summary = labels.joinToString("并"))
    }
}
