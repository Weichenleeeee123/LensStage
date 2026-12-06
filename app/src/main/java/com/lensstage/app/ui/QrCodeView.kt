package com.lensstage.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.abs
import kotlin.math.floor

/** QR Model 2, Byte mode with optional UTF-8 ECI, versions 2–5 at error correction level L. */
internal object QrCodeEncoder {
    const val QUIET_ZONE = 4
    private val dataWords = intArrayOf(34, 55, 80, 108)
    private val checkWords = intArrayOf(10, 15, 20, 26)

    fun encode(value: String): Array<BooleanArray> {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val utf8 = bytes.any { it < 0 }
        val requiredBits = 12 + bytes.size * 8 + if (utf8) 12 else 0
        val versionIndex = dataWords.indexOfFirst { requiredBits <= it * 8 }
        require(versionIndex >= 0) { "The QR payload exceeds the supported byte capacity" }
        val data = payload(bytes, utf8, dataWords[versionIndex])
        val words = data + reedSolomon(data, checkWords[versionIndex])
        val size = 17 + 4 * (versionIndex + 2)
        val grid = Symbol(size, words)
        val modules = (0..7).map(grid::masked).minBy(::penalty)
        return Array(size + 2 * QUIET_ZONE) { row ->
            BooleanArray(size + 2 * QUIET_ZONE).also { line ->
                if (row in QUIET_ZONE until size + QUIET_ZONE) {
                    modules[row - QUIET_ZONE].copyInto(line, destinationOffset = QUIET_ZONE)
                }
            }
        }
    }

    private fun payload(bytes: ByteArray, utf8: Boolean, capacity: Int): IntArray {
        val words = IntArray(capacity)
        var position = 0
        fun put(value: Int, bits: Int) {
            for (shift in bits - 1 downTo 0) {
                val bit = (value ushr shift) and 1
                words[position / 8] = words[position / 8] or (bit shl (7 - position % 8))
                position++
            }
        }
        if (utf8) {
            put(0b0111, 4) // Extended Channel Interpretation
            put(26, 8) // UTF-8
        }
        put(0b0100, 4)
        put(bytes.size, 8)
        for (byte in bytes) put(byte.toInt() and 0xff, 8)
        put(0, minOf(4, capacity * 8 - position))
        put(0, (8 - position % 8) % 8)
        var padding = 0xec
        while (position < capacity * 8) {
            put(padding, 8)
            padding = padding xor 0xfd // Alternate 0xEC and 0x11.
        }
        return words
    }

    private fun reedSolomon(data: IntArray, degree: Int): IntArray {
        // Each of the supported versions has one RS block at level L.
        var generator = intArrayOf(1)
        var root = 1
        repeat(degree) {
            val next = IntArray(generator.size + 1)
            for ((index, coefficient) in generator.withIndex()) {
                next[index] = next[index] xor coefficient
                next[index + 1] = next[index + 1] xor multiply(coefficient, root)
            }
            generator = next
            root = multiply(root, 2)
        }
        val remainder = data.copyOf(data.size + degree)
        for (index in data.indices) {
            val lead = remainder[index]
            if (lead == 0) continue
            for (offset in generator.indices) {
                remainder[index + offset] = remainder[index + offset] xor multiply(generator[offset], lead)
            }
        }
        return remainder.copyOfRange(data.size, remainder.size)
    }

    private fun multiply(left: Int, right: Int): Int {
        var product = 0
        var factor = left
        repeat(8) { bit ->
            if ((right and (1 shl bit)) != 0) product = product xor factor
            factor = factor shl 1
            if ((factor and 0x100) != 0) factor = factor xor 0x11d
        }
        return product
    }

    private class Symbol(private val size: Int, words: IntArray) {
        private val pattern = Array(size) { BooleanArray(size) }
        private val reserved = Array(size) { BooleanArray(size) }
        private val formatPositions = formatLocations(size)

        init {
            for (coordinate in 8 until size - 8) {
                function(6, coordinate, coordinate % 2 == 0)
                function(coordinate, 6, coordinate % 2 == 0)
            }
            finder(3, 3)
            finder(size - 4, 3)
            finder(3, size - 4)
            val alignment = size - 7
            for (dy in -2..2) for (dx in -2..2) {
                function(alignment + dx, alignment + dy, maxOf(abs(dx), abs(dy)) != 1)
            }
            for ((x, y, _) in formatPositions) function(x, y, false)
            function(8, size - 8, true)

            var bit = 0
            var right = size - 1
            var upwards = true
            while (right >= 1) {
                if (right == 6) right--
                for (row in 0 until size) {
                    val y = if (upwards) size - 1 - row else row
                    for (x in right downTo right - 1) {
                        if (!reserved[y][x] && bit < words.size * 8) {
                            pattern[y][x] = ((words[bit / 8] ushr (7 - bit % 8)) and 1) == 1
                            bit++
                        }
                    }
                }
                right -= 2
                upwards = !upwards
            }
            check(bit == words.size * 8)
        }

        fun masked(mask: Int): Array<BooleanArray> {
            val matrix = Array(size) { y ->
                BooleanArray(size) { x -> pattern[y][x] xor (!reserved[y][x] && maskAt(mask, x, y)) }
            }
            val formatData = 0b01000 or mask // Level L has format bits 01.
            var remainder = formatData shl 10
            for (bit in 14 downTo 10) {
                if (((remainder ushr bit) and 1) == 1) remainder = remainder xor (0x537 shl (bit - 10))
            }
            val format = ((formatData shl 10) or remainder) xor 0x5412
            for ((x, y, bit) in formatPositions) matrix[y][x] = ((format ushr bit) and 1) == 1
            return matrix
        }

        private fun finder(centerX: Int, centerY: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = centerX + dx
                val y = centerY + dy
                if (x in 0 until size && y in 0 until size) {
                    val ring = maxOf(abs(dx), abs(dy))
                    function(x, y, ring != 2 && ring != 4)
                }
            }
        }

        private fun function(x: Int, y: Int, dark: Boolean) {
            pattern[y][x] = dark
            reserved[y][x] = true
        }

        private fun formatLocations(width: Int): List<Triple<Int, Int, Int>> = buildList {
            for (bit in 0..5) add(Triple(8, bit, bit))
            add(Triple(8, 7, 6))
            add(Triple(8, 8, 7))
            add(Triple(7, 8, 8))
            for (bit in 9..14) add(Triple(14 - bit, 8, bit))
            for (bit in 0..7) add(Triple(width - 1 - bit, 8, bit))
            for (bit in 8..14) add(Triple(8, width - 15 + bit, bit))
        }

        private fun maskAt(mask: Int, x: Int, y: Int): Boolean = when (mask) {
            0 -> (x + y) % 2 == 0
            1 -> y % 2 == 0
            2 -> x % 3 == 0
            3 -> (x + y) % 3 == 0
            4 -> (y / 2 + x / 3) % 2 == 0
            5 -> x * y % 2 + x * y % 3 == 0
            6 -> (x * y % 2 + x * y % 3) % 2 == 0
            else -> ((x + y) % 2 + x * y % 3) % 2 == 0
        }
    }

    private fun penalty(matrix: Array<BooleanArray>): Int {
        val size = matrix.size
        var score = 0
        fun lineScore(darkAt: (Int) -> Boolean): Int {
            var line = 0
            var run = 0
            var pattern = 0
            var previous = false
            for (index in 0 until size) {
                val dark = darkAt(index)
                run = if (index > 0 && dark == previous) run + 1 else 1
                if (run == 5) line += 3
                if (run > 5) line++
                previous = dark
                pattern = ((pattern shl 1) or if (dark) 1 else 0) and 0x7ff
                if (index >= 10 && (pattern == 0b00001011101 || pattern == 0b10111010000)) line += 40
            }
            return line
        }
        for (index in matrix.indices) {
            score += lineScore { matrix[index][it] }
            score += lineScore { matrix[it][index] }
        }
        for (y in 1 until size) for (x in 1 until size) {
            val dark = matrix[y][x]
            if (dark == matrix[y - 1][x] && dark == matrix[y][x - 1] && dark == matrix[y - 1][x - 1]) score += 3
        }
        val darkCount = matrix.sumOf { line -> line.count { it } }
        val total = size * size
        return score + 10 * (abs(20 * darkCount - 10 * total) / total)
    }
}

@Composable
internal fun QrCodeView(value: String, modifier: Modifier = Modifier) {
    val matrix = remember(value) { QrCodeEncoder.encode(value) }
    Canvas(modifier.semantics { contentDescription = "局域网下载二维码" }) {
        drawRect(Color.White)
        val module = floor(minOf(size.width, size.height) / matrix.size)
        if (module < 1f) return@Canvas
        val left = floor((size.width - matrix.size * module) / 2)
        val top = floor((size.height - matrix.size * module) / 2)
        val square = Size(module, module)
        for ((y, row) in matrix.withIndex()) for ((x, dark) in row.withIndex()) {
            if (dark) drawRect(Color.Black, Offset(left + x * module, top + y * module), square)
        }
    }
}
