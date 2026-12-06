package com.lensstage.app

import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.MotionClip
import com.lensstage.app.domain.MotionSample
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.openingSet
import com.lensstage.app.state.LanExportServer
import com.lensstage.app.state.SceneExportResult
import com.lensstage.app.state.SetState
import com.lensstage.app.state.StoryboardExporter
import com.lensstage.app.state.discoverLanIpv4
import com.lensstage.app.ui.QrCodeEncoder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.math.abs

class Wave2StoryboardDeliveryTest {
    private val action = "望向镜头 <缓慢>"
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 1)
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1)
    private val clip = "scene test clip".toByteArray()

    private fun exportScene(): SceneExportResult {
        val root = Files.createTempDirectory("lensstage-scene-pack").toFile()
        fun media(name: String, bytes: ByteArray) = File(root, name).apply { writeBytes(bytes) }
        val start = Camera()
        val end = Camera(V3(0f, 1f, -1.2f))
        val samples = listOf(MotionSample(0, start), MotionSample(2_500, end))
        val analysis = MotionTranslator.analyze(samples, 85, Style.RAIN, "夜景", openingSet)
        val motion = MotionClip(samples, analysis, end, media("moving-end.png", png), "asset:end.jpg")
        val first = Still("moving-7", 7, 85, Style.RAIN, "夜景", start, "Wet asphalt",
            media("moving-start.png", png), 33.0, media("moving-start.jpg", jpeg).absolutePath,
            motion = motion, aspectScope = true, videoPath = media("test.mp4", clip).absolutePath,
            starred = true, actionPrompt = action)
        val second = Still("static-2", 2, 24, Style.NEON, "夜景", start, "Wide",
            media("static-start.png", png), 12.0)
        val scene = SetState(script = "第 2 场 <雨夜>\n巷口", board = listOf(first, second), props = openingSet)
        return StoryboardExporter.exportScenePack(File(root, "exports"), scene) { path ->
            jpeg.takeIf { path == "end.jpg" }
        }
    }

    @Test fun sceneZipContainsOrderedShotAssetsPromptsSheetAndManifest() {
        val result = exportScene()
        val first = "shot01_moving"
        val second = "shot02_static"
        val prompts = File(result.directory, "storyboard_prompts.md").readText()
        val sheet = File(result.directory, "storyboard_sheet.html").readText()
        val manifest = JSONObject(result.manifest.readText())
        assertTrue(prompts.indexOf("镜头 07") in 0 until prompts.indexOf("镜头 02"))
        assertTrue(prompts.contains("85 mm · 2.39:1"))
        assertTrue(prompts.contains("演员表演与动作：$action"))
        assertTrue(prompts.contains("Actor performance and action: $action"))
        assertTrue(sheet.contains("第 2 场 &lt;雨夜&gt;"))
        assertTrue(sheet.contains("望向镜头 &lt;缓慢&gt;"))
        assertTrue(sheet.contains("src=\"$first/cinema_clip.mp4\""))
        assertTrue(sheet.contains("poster=\"$first/first_frame_still.jpg\""))
        assertTrue(sheet.contains("src=\"$first/last_frame_still.jpg\""))
        assertTrue(sheet.contains("src=\"$second/first_frame_guide.png\""))
        assertEquals(2, manifest.getInt("shotCount"))
        val shots = manifest.getJSONArray("shots")
        assertEquals(7, shots.getJSONObject(0).getInt("number"))
        assertTrue(shots.getJSONObject(0).getBoolean("starred"))
        assertEquals(action, shots.getJSONObject(0).getString("actionPrompt"))
        assertEquals(2, shots.getJSONObject(1).getInt("number"))
        assertEquals(listOf(7, 2), result.shots.map { it.number })

        ZipFile(result.zip).use { zip ->
            val entries = setOf("storyboard_prompts.md", "storyboard_sheet.html", "scene_manifest.json",
                "$first/first_frame_guide.png", "$first/first_frame_still.jpg", "$first/last_frame_guide.png",
                "$first/last_frame_still.jpg", "$first/cinema_clip.mp4", "$first/camera_motion.json",
                "$first/jimeng_kling_prompt.txt", "$second/first_frame_guide.png", "$second/camera_motion.json",
                "$second/jimeng_kling_prompt.txt")
            assertEquals(entries, zip.entries().toList().map { it.name }.toSet())
            for (name in entries) {
                val zipped = zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
                assertArrayEquals(File(result.directory, name).readBytes(), zipped)
            }
            assertArrayEquals(clip, zip.getInputStream(zip.getEntry("$first/cinema_clip.mp4")).use { it.readBytes() })
        }
    }

    @Test fun lanServerReturnsPageManifestAndExactZipBytesAndReleasesPort() {
        val export = exportScene()
        val server = LanExportServer(export.zip, export.title, export.shots, export.manifest, address = "127.0.0.1")
        fun connect(path: String): HttpURLConnection =
            (URI(server.url + path).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_000
            }

        val port = server.port
        server.use {
            val page = connect("")
            assertEquals(200, page.responseCode)
            assertTrue(page.contentType.startsWith("text/html"))
            val html = page.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            assertTrue(html.contains("下载完整制片包"))
            assertTrue(html.contains("第 2 场 &lt;雨夜&gt;"))
            assertTrue(html.contains("85 mm"))
            page.disconnect()

            val zip = connect("download.zip")
            assertEquals(200, zip.responseCode)
            assertEquals("application/zip", zip.contentType)
            assertEquals("attachment; filename=\"${export.zip.name}\"", zip.getHeaderField("Content-Disposition"))
            assertEquals(export.zip.length(), zip.contentLengthLong)
            assertArrayEquals(export.zip.readBytes(), zip.inputStream.use { it.readBytes() })
            zip.disconnect()

            val manifest = connect("manifest.json")
            assertEquals(200, manifest.responseCode)
            assertArrayEquals(export.manifest.readBytes(), manifest.inputStream.use { it.readBytes() })
            manifest.disconnect()

            val missing = connect("missing")
            assertEquals(404, missing.responseCode)
            missing.disconnect()
        }
        assertThrows(java.io.IOException::class.java) {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1_000) }
        }
        assertTrue(InetAddress.getByName(discoverLanIpv4()) is Inet4Address)
    }

    @Test fun qrHasDeterministicFinderPatternsAndFourModuleQuietZone() {
        val url = "http://192.168.1.50:8080/"
        val matrix = QrCodeEncoder.encode(url)
        val size = 25 + 2 * QrCodeEncoder.QUIET_ZONE
        assertEquals(size, matrix.size)
        assertTrue(matrix.all { it.size == size })
        val quiet = QrCodeEncoder.QUIET_ZONE
        for (y in matrix.indices) for (x in matrix.indices) {
            if (minOf(y, x, size - y - 1, size - x - 1) < quiet) assertFalse(matrix[y][x])
        }
        val near = quiet + 3
        val far = size - quiet - 4
        for ((cx, cy) in listOf(near to near, far to near, near to far)) {
            for (y in -3..3) for (x in -3..3) {
                assertEquals(maxOf(abs(x), abs(y)) != 2, matrix[cy + y][cx + x])
            }
        }
        assertTrue(matrix.contentDeepEquals(QrCodeEncoder.encode(url)))
        assertFalse(matrix.contentDeepEquals(QrCodeEncoder.encode(url.replace("8080", "8081"))))
        for ((bytes, expected) in listOf(32 to 33, 33 to 37, 54 to 41, 79 to 45, 106 to 45)) {
            assertEquals(expected, QrCodeEncoder.encode("a".repeat(bytes)).size)
        }
        assertThrows(IllegalArgumentException::class.java) { QrCodeEncoder.encode("a".repeat(107)) }
    }
}
