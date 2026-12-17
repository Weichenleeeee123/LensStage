package com.lensstage.app.ai

import com.lensstage.app.domain.*

/** Pass cross-object constraints to isolated mesh jobs, including constraints on later copies. */
internal class MeshRequirements(
    private val graph: DirectorGraph,
    instances: List<Int>,
    private val joints: Set<Set<String>>,
) {
    private val occupants = instances.associateWith { id ->
        graph.nodes.indices.filter { graph.nodes[it].under == graph.nodes[id].key }
    }.filterValues { it.isNotEmpty() }

    fun prompt() = buildString {
        for (pair in joints) appendLine("必需连接 join(\"${pair.first()}\",\"${pair.last()}\")")
        for ((_, actors) in occupants) {
            appendLine("结构下方须容纳 ${actors.size} 名演员。")
            for (id in actors) {
                val b = propBounds(stock(id, checkNotNull(graph.nodes[id].pose), V3()))
                val span = b.max + b.min * -1f
                appendLine("留一块宽 ${span.x+.2f}、高 ${span.y+.12f}、深 ${span.z+.2f} 米的净空，顶面覆盖头顶。支柱、设备等须避开该空间，不生成演员。")
            }
        }
    }

    fun validate(model: Model.CodeMesh, report: CompileReport) {
        val missing = joints - report.joints
        if (missing.isNotEmpty()) throw CodeCadException("缺少指定连接 $missing，请补齐 part 和 join 并确保接触")
        for ((id, actors) in occupants) {
            // Probe each instance in isolation. Parallel jobs never mutate the shared layout.
            val shape = Prop(id, model, V3(), V3(y = graph.nodes[id].yaw))
            val b = propBounds(shape)
            val cover = shape.copy(position = V3(-b.center.x, -b.min.y, -b.center.z))
            val cast = actors.map { i ->
                val node = graph.nodes[i]
                stock(i, checkNotNull(node.pose), V3(), node.yaw)
            }
            try {
                arrangeDressing(cast, listOf(cover), fillDefaults = false,
                    underTargets = actors.associateWith { id })
            } catch (_: CustomMeshUnavailable) {
                throw CodeCadException("模型下方净空不足。请扩大顶面，将实体移到一侧，给 ${actors.size} 人留下连续无遮挡的站位。")
            }
        }
    }
}
