package com.lensstage.app.domain

data class CompileReport(
    val parts: List<MeshPart>,
    val vertexCount: Int,
    val triangleCount: Int,
    val compileMillis: Double,
    internal val emissionBounds: List<Bounds3> = emptyList()
)

internal data class MeshBudget(val vertices: Int = CodeCadEngine.MAX_VERTICES, val triangles: Int = CodeCadEngine.MAX_TRIANGLES)

class CodeCadException(
    message: String,
    val line: Int = 0
) : IllegalArgumentException(if (line > 0) "第 $line 行: $message" else message)
