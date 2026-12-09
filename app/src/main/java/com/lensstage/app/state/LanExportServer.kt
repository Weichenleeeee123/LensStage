package com.lensstage.app.state

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Hosts one immutable export while its transfer sheet is open. */
internal class LanExportServer(
    private val zip: File,
    title: String,
    shots: List<ExportShotSummary>,
    private val manifest: File? = null,
    address: String = discoverLanIpv4(),
    exportDir: File? = null,
    shotDetails: List<LanShotDetail> = emptyList(),
) : AutoCloseable {
    private val root = exportDir?.canonicalFile
    private val page = downloadPage(title, shots, manifest?.isFile == true, shotDetails.takeIf { root != null }.orEmpty())
        .toByteArray()
    private val server = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val executor = Executors.newFixedThreadPool(4) { task ->
        Thread(task, "LensStage LAN export").apply { isDaemon = true }
    }
    val port: Int = server.localPort
    val url = "http://$address:$port/"

    init {
        executor.execute {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                clients.add(client)
                try {
                    executor.execute {
                        try {
                            client.use { if (!server.isClosed) respond(it) }
                        } catch (_: java.io.IOException) {
                            // A browser can cancel a download by closing the connection.
                        } finally {
                            clients.remove(client)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    clients.remove(client)
                    client.close()
                }
            }
        }
    }

    fun stop() {
        server.close()
        for (client in clients) runCatching { client.close() }
        executor.shutdownNow()
    }

    override fun close() = stop()

    private fun respond(client: Socket) {
        client.soTimeout = 5_000
        val input = client.getInputStream().buffered()
        val request = input.readHttpLine()?.split(' ', limit = 3) ?: return
        if (request.size != 3 || !request[2].startsWith("HTTP/1.")) return
        var header = input.readHttpLine() ?: return
        var count = 0
        var range: String? = null
        while (header.isNotEmpty() && count++ < 64) {
            if (header.substringBefore(':').equals("Range", ignoreCase = true)) range = header.substringAfter(':').trim()
            header = input.readHttpLine() ?: return
        }
        if (header.isNotEmpty()) return
        val output = client.getOutputStream().buffered()
        val headOnly = request[0] == "HEAD"
        when {
            request[0] != "GET" && !headOnly ->
                output.reply("405 Method Not Allowed", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            else -> when (val path = request[1].substringBefore('?')) {
                "/" -> output.reply("200 OK", "text/html; charset=utf-8", page, headOnly)
                "/download.zip" -> {
                    val filename = zip.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    output.sendFile(zip, "application/zip", headOnly, filename)
                }
                "/manifest.json" -> output.sendFile(manifest, "application/json; charset=utf-8", headOnly)
                else -> if (path.startsWith("/files/")) {
                    output.sendAsset(path.removePrefix("/files/"), headOnly, range)
                } else output.reply("404 Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            }
        }
        output.flush()
    }

    private fun OutputStream.sendAsset(raw: String, headOnly: Boolean, range: String?) {
        val relative = runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrNull()
        val directory = root
        if (relative.isNullOrEmpty() || directory == null || relative.any { it == '\u0000' || it == '\\' || it == ':' } ||
            relative.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            reply("403 Forbidden", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        val target = File(directory, relative).canonicalFile
        if (!target.toPath().startsWith(directory.toPath()) || !target.isFile) {
            reply("404 Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        val type = when (target.extension.lowercase(Locale.ROOT)) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "mp4" -> "video/mp4"
            "json" -> "application/json; charset=utf-8"
            "txt" -> "text/plain; charset=utf-8"
            "md" -> "text/markdown; charset=utf-8"
            "html" -> "text/html; charset=utf-8"
            else -> "application/octet-stream"
        }
        if (type != "video/mp4" || range == null) {
            sendFile(target, type, headOnly)
            return
        }
        RandomAccessFile(target, "r").use { file ->
            val size = file.length()
            val bounds = Regex("bytes=([0-9]*)-([0-9]*)").matchEntire(range)?.groupValues
            val first = bounds?.get(1)?.toLongOrNull()
            val last = bounds?.get(2)?.toLongOrNull()
            val start = first ?: last?.let { (size - it).coerceAtLeast(0) }
            val end = if (first == null) size - 1 else minOf(last ?: size - 1, size - 1)
            if (start == null || start > end) {
                headers("416 Range Not Satisfiable", type, 0, extra = "Content-Range: bytes */$size\r\n")
                return
            }
            var remaining = end - start + 1
            headers("206 Partial Content", type, remaining,
                extra = "Accept-Ranges: bytes\r\nContent-Range: bytes $start-$end/$size\r\n")
            if (headOnly) return
            file.seek(start)
            val buffer = ByteArray(8192)
            while (remaining > 0) {
                val read = file.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (read < 0) break
                write(buffer, 0, read)
                remaining -= read
            }
        }
    }

    private fun OutputStream.sendFile(file: File?, type: String, headOnly: Boolean, filename: String? = null) {
        if (file == null || !file.isFile) {
            reply("404 Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        file.inputStream().use { stream ->
            headers("200 OK", type, stream.channel.size(), filename,
                extra = if (type == "video/mp4") "Accept-Ranges: bytes\r\n" else "")
            if (!headOnly) stream.copyTo(this)
        }
    }

    private fun OutputStream.reply(status: String, type: String, body: ByteArray, headOnly: Boolean) {
        headers(status, type, body.size.toLong())
        if (!headOnly) write(body)
    }

    private fun OutputStream.headers(status: String, type: String, length: Long, filename: String? = null, extra: String = "") {
        val response = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $type\r\nContent-Length: $length\r\n")
            if (filename != null) append("Content-Disposition: attachment; filename=\"$filename\"\r\n")
            append(extra)
            append("Connection: close\r\nCache-Control: no-store\r\n\r\n")
        }
        write(response.toByteArray(Charsets.US_ASCII))
    }

    private fun InputStream.readHttpLine(): String? {
        val line = StringBuilder()
        repeat(8192) {
            when (val byte = read()) {
                -1 -> return null
                10 -> return line.toString().trimEnd('\r')
                else -> line.append(byte.toChar())
            }
        }
        return null
    }

    private fun downloadPage(
        title: String, shots: List<ExportShotSummary>, includeManifest: Boolean, details: List<LanShotDetail>,
    ): String {
        val rows = shots.joinToString("\n") { shot ->
            "<tr><th scope=\"row\">镜头 ${shot.number}</th><td>${shot.focal} mm</td><td>${htmlEscape(shot.aspect)}</td><td>${htmlEscape(shot.motion)}</td></tr>"
        }
        val starredCount = details.count { it.starred }
        val showFilter = starredCount in 1 until details.size
        val aspects = shots.map { it.aspect }.distinct().joinToString(" / ")
        val sizeLabel = formatBytes(zip.length())
        val singleShotClass = if (details.size == 1) " shots-single" else ""
        val filterBar = if (showFilter) {
            """
            <div class="toolbar" role="tablist" aria-label="镜头筛选">
              <button type="button" class="seg active" data-filter="all">全部镜头 (${details.size})</button>
              <button type="button" class="seg" data-filter="starred">★ 仅看星标 ($starredCount)</button>
            </div>
            """.trimIndent()
        } else ""
        val body = if (details.isEmpty()) {
            """
            <div class="table-card">
              <table>
                <thead><tr><th>镜头</th><th>焦段</th><th>画幅</th><th>运镜</th></tr></thead>
                <tbody>$rows</tbody>
              </table>
            </div>
            """.trimIndent()
        } else {
            details.joinToString("\n", "$filterBar<section class=\"shots$singleShotClass\" aria-label=\"分镜列表\">", "</section>", transform = ::shotCard)
        }
        val iconDownload = "<svg class=\"ic\" viewBox=\"0 0 16 16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.7\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M8 2.5v8m0 0L4.8 7.3M8 10.5l3.2-3.2M2.5 13h11\"/></svg>"
        val iconJson = "<svg class=\"ic\" viewBox=\"0 0 16 16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.6\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M6 3.5c-1 0-1.5.6-1.5 1.6v1.5c0 .7-.4 1.1-1 1.4.6.3 1 .7 1 1.4v1.5c0 1 .5 1.6 1.5 1.6M10 3.5c1 0 1.5.6 1.5 1.6v1.5c0 .7.4 1.1 1 1.4-.6.3-1 .7-1 1.4v1.5c0 1-.5 1.6-1.5 1.6\"/></svg>"
        val metaChips = buildString {
            append("<span class=\"meta-pill\">共 ${shots.size} 镜</span>")
            if (starredCount > 0) append("<span class=\"meta-pill star\">★ 星标 $starredCount 镜</span>")
            if (aspects.isNotBlank()) append("<span class=\"meta-pill mono\">${htmlEscape(aspects)}</span>")
        }
        return """
            <!doctype html>
            <html lang="zh-CN">
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>${htmlEscape(title)} · LensStage 造景台</title>
            <style>
            :root {
              color-scheme: dark;
              --bg: #09090b;
              --bg-elev: #111115;
              --bg-well: #0c0c0f;
              --bg-chip: #18181d;
              --bg-chip-hover: #24242c;
              --border: rgba(255, 255, 255, 0.09);
              --border-strong: rgba(255, 255, 255, 0.18);
              --ink: #f5f5f7;
              --ink-soft: #b8b8c2;
              --ink-muted: #7e7e8a;
              --accent: #f5f5f7;
              --accent-ink: #09090b;
              --star: #ffc56d;
              --crimson: #e53935;
              --ok: #5eead4;
              --sans: "PingFang SC", "HarmonyOS Sans SC", "MiSans", "Microsoft YaHei UI", -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
              --mono: "JetBrains Mono", "SFMono-Regular", ui-monospace, Menlo, Consolas, monospace;
            }
            * { box-sizing: border-box; }
            html, body { margin: 0; padding: 0; background: var(--bg); color: var(--ink); font-family: var(--sans); -webkit-font-smoothing: antialiased; }
            body {
              min-height: 100vh;
              background-image:
                radial-gradient(64rem 34rem at 18% -8%, rgba(255, 255, 255, 0.055), transparent 62%),
                radial-gradient(48rem 26rem at 88% 0%, rgba(255, 197, 109, 0.04), transparent 58%);
            }
            main { max-width: 1220px; margin: 0 auto; padding: clamp(20px, 4vw, 48px) clamp(16px, 3vw, 32px) 64px; }
            .ic { width: 15px; height: 15px; flex: 0 0 auto; }
            .mono { font-family: var(--mono); font-variant-numeric: tabular-nums; }

            header.hero {
              display: flex; flex-wrap: wrap; align-items: flex-end; justify-content: space-between;
              gap: 20px 28px; padding-bottom: 24px; margin-bottom: 28px;
              border-bottom: 1px solid var(--border);
            }
            .hero-id { min-width: 0; flex: 1 1 360px; }
            .eyebrow {
              display: inline-flex; align-items: center; gap: 8px;
              font-size: 12px; font-weight: 600; letter-spacing: 0.12em; text-transform: uppercase;
              color: var(--ink-muted); margin-bottom: 10px;
            }
            .tally {
              width: 7px; height: 7px; border-radius: 999px; background: var(--crimson);
              box-shadow: 0 0 10px rgba(229, 57, 53, 0.75);
            }
            h1 {
              margin: 0; font-size: clamp(24px, 3.6vw, 38px); font-weight: 700;
              line-height: 1.18; letter-spacing: -0.02em; color: var(--ink); overflow-wrap: anywhere;
            }
            .meta-row { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 14px; }
            .meta-pill {
              display: inline-flex; align-items: center; gap: 5px;
              padding: 4px 11px; border-radius: 999px; font-size: 12.5px; font-weight: 500;
              background: rgba(255, 255, 255, 0.055); border: 1px solid var(--border); color: var(--ink-soft);
            }
            .meta-pill.star { color: var(--star); border-color: rgba(255, 197, 109, 0.28); background: rgba(255, 197, 109, 0.08); }

            .deliver { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
            .download, .ghost-link {
              display: inline-flex; align-items: center; justify-content: center; gap: 8px;
              min-height: 44px; padding: 0 18px; border-radius: 999px;
              font-size: 14px; font-weight: 600; text-decoration: none;
              transition: transform 0.15s ease, background 0.15s ease, border-color 0.15s ease;
            }
            .download {
              background: var(--accent); color: var(--accent-ink);
              box-shadow: 0 6px 24px rgba(255, 255, 255, 0.12);
            }
            .download:hover { background: #ffffff; transform: translateY(-1px); }
            .size-tag {
              font-family: var(--mono); font-size: 11.5px; font-weight: 600;
              padding: 2px 7px; border-radius: 999px; background: rgba(9, 9, 11, 0.12); color: #27272a;
            }
            .ghost-link {
              background: var(--bg-chip); color: var(--ink); border: 1px solid var(--border);
            }
            .ghost-link:hover { background: var(--bg-chip-hover); border-color: var(--border-strong); }

            .toolbar {
              display: inline-flex; gap: 4px; padding: 4px; margin-bottom: 20px;
              background: var(--bg-elev); border: 1px solid var(--border); border-radius: 999px;
            }
            .seg {
              border: 0; background: transparent; color: var(--ink-soft); cursor: pointer;
              padding: 7px 14px; border-radius: 999px; font: 600 13px/1 var(--sans);
              transition: background 0.15s ease, color 0.15s ease;
            }
            .seg.active { background: var(--accent); color: var(--accent-ink); }
            .seg:hover:not(.active) { color: var(--ink); }

            .shots {
              display: grid;
              grid-template-columns: repeat(auto-fit, minmax(min(100%, 490px), 1fr));
              gap: 24px;
            }
            .shots-single { grid-template-columns: minmax(min(100%, 490px), 780px); justify-content: center; }

            article.shot-card {
              min-width: 0; display: flex; flex-direction: column;
              background: var(--bg-elev); border: 1px solid var(--border); border-radius: 20px;
              overflow: hidden; box-shadow: 0 16px 40px rgba(0, 0, 0, 0.42);
              transition: border-color 0.2s ease, transform 0.2s ease;
            }
            article.shot-card:hover { border-color: var(--border-strong); }
            article.shot-card[hidden] { display: none; }

            .stage {
              position: relative; background: #050507; overflow: hidden;
              border-bottom: 1px solid var(--border);
            }
            .stage-media { position: relative; width: 100%; background: #050507; }
            .stage-media.scope { aspect-ratio: 2.39 / 1; }
            .stage-media.wide { aspect-ratio: 16 / 9; }
            .stage-media img.hero-img {
              display: block; width: 100%; height: 100%; object-fit: cover; cursor: zoom-in;
              background: #050507; transition: transform 0.25s ease;
            }
            .stage-media img.hero-img:hover { transform: scale(1.015); }
            .stage-media video.hero-video {
              display: block; width: 100%; height: 100%; object-fit: contain; background: #000;
            }
            .stage-media [hidden] { display: none; }

            .hud-tl, .hud-tr {
              position: absolute; top: 12px; z-index: 2; display: flex; align-items: center; gap: 6px;
            }
            .hud-tl { left: 12px; }
            .hud-tr { right: 12px; }
            .slate-badge {
              display: inline-flex; align-items: center; gap: 7px;
              padding: 5px 11px; border-radius: 999px;
              background: rgba(9, 9, 11, 0.74); backdrop-filter: blur(12px); -webkit-backdrop-filter: blur(12px);
              border: 1px solid rgba(255, 255, 255, 0.14); font-size: 12.5px; color: var(--ink);
            }
            .shot-num { font-family: var(--mono); font-weight: 700; color: #fff; font-size: 13px; letter-spacing: 0.02em; }
            .spec-sep { color: rgba(255, 255, 255, 0.3); }
            .spec { font-family: var(--mono); color: var(--ink-soft); font-size: 12px; }
            .star-dot { color: var(--star); font-size: 13px; line-height: 1; }
            .view-pill {
              padding: 4px 10px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
              background: rgba(9, 9, 11, 0.72); backdrop-filter: blur(12px); -webkit-backdrop-filter: blur(12px);
              border: 1px solid rgba(255, 255, 255, 0.14); color: var(--ink-soft);
            }
            .zoom-btn {
              display: inline-flex; align-items: center; justify-content: center;
              width: 30px; height: 30px; border-radius: 999px; cursor: pointer;
              background: rgba(9, 9, 11, 0.72); backdrop-filter: blur(12px); -webkit-backdrop-filter: blur(12px);
              border: 1px solid rgba(255, 255, 255, 0.16); color: var(--ink); padding: 0;
              transition: background 0.15s ease, border-color 0.15s ease;
            }
            .zoom-btn:hover { background: rgba(255, 255, 255, 0.18); border-color: rgba(255, 255, 255, 0.35); }

            .filmstrip {
              display: flex; align-items: center; gap: 8px; padding: 10px 14px;
              background: #0c0c10; border-bottom: 1px solid var(--border); overflow-x: auto;
            }
            .thumb-btn {
              display: inline-flex; align-items: center; gap: 8px; flex: 0 0 auto;
              padding: 4px 10px 4px 4px; border-radius: 10px; cursor: pointer;
              background: rgba(255, 255, 255, 0.04); border: 1px solid var(--border);
              color: var(--ink-soft); font: 500 12px/1.2 var(--sans);
              transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease;
            }
            .thumb-btn:hover { background: rgba(255, 255, 255, 0.08); color: var(--ink); }
            .thumb-btn.active {
              border-color: rgba(245, 245, 247, 0.72); background: rgba(245, 245, 247, 0.11); color: #fff;
            }
            .thumb-btn img {
              display: block; width: 56px; height: 30px; object-fit: cover;
              border-radius: 6px; background: #050507;
            }
            .thumb-badge {
              display: inline-flex; align-items: center; justify-content: center;
              width: 56px; height: 30px; border-radius: 6px; background: #1c1c22; color: #fff;
              font-size: 11px; font-weight: 700;
            }
            .thumb-arrow { color: var(--ink-muted); font-size: 12px; user-select: none; }

            .info { padding: 18px 20px 20px; display: flex; flex-direction: column; gap: 14px; flex: 1; }
            .meta-line {
              display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px;
            }
            .motion-tag {
              display: inline-flex; align-items: center; gap: 7px;
              font-size: 13.5px; font-weight: 600; color: var(--ink);
            }
            .motion-dot { width: 6px; height: 6px; border-radius: 999px; background: var(--ink-soft); }
            .action-note {
              margin: 0; padding: 9px 12px; border-radius: 10px;
              background: rgba(255, 197, 109, 0.07); border: 1px solid rgba(255, 197, 109, 0.2);
              color: #f3dfb8; font-size: 13px; line-height: 1.5; overflow-wrap: anywhere;
            }
            .action-note strong { color: var(--star); font-weight: 600; margin-right: 6px; }

            .prompt-box {
              background: var(--bg-well); border: 1px solid var(--border); border-radius: 14px;
              padding: 12px 14px; display: flex; flex-direction: column; gap: 10px;
            }
            .prompt-head {
              display: flex; align-items: center; justify-content: space-between; gap: 8px;
            }
            .prompt-title { font-size: 12px; font-weight: 600; color: var(--ink-muted); letter-spacing: 0.03em; }
            .lang-tabs { display: inline-flex; gap: 4px; background: rgba(255, 255, 255, 0.04); padding: 2px; border-radius: 8px; }
            .lang-tab {
              border: 0; background: transparent; color: var(--ink-muted); cursor: pointer;
              padding: 4px 9px; border-radius: 6px; font: 600 11.5px/1 var(--sans);
              transition: background 0.15s ease, color 0.15s ease;
            }
            .lang-tab.active { background: rgba(255, 255, 255, 0.14); color: var(--ink); }
            .prompt-preview {
              margin: 0; font-size: 13px; line-height: 1.6; color: var(--ink-soft);
              display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden;
              overflow-wrap: anywhere; cursor: pointer;
            }
            .prompt-preview.expanded { display: block; -webkit-line-clamp: unset; }
            .copy-actions { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 8px; }
            .copy-btn {
              display: inline-flex; align-items: center; justify-content: center; gap: 6px;
              min-height: 38px; padding: 7px 12px; border-radius: 10px; cursor: pointer;
              font: 600 12.5px/1.2 var(--sans); border: 1px solid var(--border-strong);
              background: var(--bg-chip); color: var(--ink);
              transition: background 0.15s ease, border-color 0.15s ease, color 0.15s ease, transform 0.12s ease;
            }
            .copy-btn.primary-copy { background: rgba(245, 245, 247, 0.12); border-color: rgba(245, 245, 247, 0.28); }
            .copy-btn:hover { background: var(--bg-chip-hover); border-color: rgba(255, 255, 255, 0.34); }
            .copy-btn.copied { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); }

            .assets { display: flex; flex-direction: column; gap: 8px; padding-top: 2px; }
            .assets-label { font-size: 11.5px; font-weight: 600; color: var(--ink-muted); letter-spacing: 0.04em; }
            .file-links { display: flex; flex-wrap: wrap; gap: 6px; }
            .chip {
              display: inline-flex; align-items: center; gap: 4px;
              padding: 5px 9px; border-radius: 999px; font-size: 11.5px; font-weight: 500;
              text-decoration: none; color: var(--ink-soft);
              background: rgba(255, 255, 255, 0.04); border: 1px solid var(--border);
              transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
            }
            .chip:hover { background: rgba(255, 255, 255, 0.11); color: #fff; border-color: var(--border-strong); }

            .table-card {
              background: var(--bg-elev); border: 1px solid var(--border); border-radius: 18px;
              overflow: hidden;
            }
            table { width: 100%; border-collapse: collapse; text-align: left; font-variant-numeric: tabular-nums; }
            th, td { border-bottom: 1px solid var(--border); padding: 14px 16px; font-size: 14px; }
            thead { background: rgba(255, 255, 255, 0.04); color: var(--ink-muted); font-size: 12.5px; }
            tbody tr:last-child th, tbody tr:last-child td { border-bottom: 0; }

            footer.foot {
              margin-top: 40px; padding-top: 18px; border-top: 1px solid var(--border);
              display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px;
              font-size: 12.5px; color: var(--ink-muted);
            }

            #toast {
              position: fixed; bottom: 24px; left: 50%; transform: translateX(-50%); z-index: 40;
              padding: 10px 18px; border-radius: 999px; font-size: 13.5px; font-weight: 600;
              background: var(--accent); color: var(--accent-ink);
              box-shadow: 0 12px 32px rgba(0, 0, 0, 0.55);
            }
            #lightbox {
              position: fixed; inset: 0; z-index: 50; display: flex; flex-direction: column;
              align-items: center; justify-content: center; gap: 16px; padding: 24px;
              background: rgba(5, 5, 7, 0.92); backdrop-filter: blur(18px); -webkit-backdrop-filter: blur(18px);
            }
            #lightbox[hidden] { display: none; }
            #lightbox img {
              max-width: min(94vw, 1380px); max-height: 78vh; border-radius: 12px;
              border: 1px solid var(--border-strong); box-shadow: 0 24px 64px rgba(0, 0, 0, 0.7);
            }
            .lb-bar { display: flex; align-items: center; gap: 12px; color: var(--ink-soft); font-size: 13.5px; }
            .lb-close {
              border: 1px solid var(--border-strong); background: var(--bg-chip); color: var(--ink);
              padding: 7px 14px; border-radius: 999px; cursor: pointer; font: 600 13px/1 var(--sans);
            }
            .lb-close:hover { background: var(--bg-chip-hover); }

            @media (max-width: 640px) {
              header.hero { padding-bottom: 18px; margin-bottom: 20px; }
              .deliver { width: 100%; flex-direction: column; align-items: stretch; }
              .download, .ghost-link { width: 100%; }
              .info { padding: 14px 16px 16px; }
              .copy-actions { grid-template-columns: 1fr; }
            }
            </style>
            <main>
            <header class="hero">
              <div class="hero-id">
                <div class="eyebrow"><span class="tally"></span>LENSSTAGE · 造景台制片交付</div>
                <h1>${htmlEscape(title)}</h1>
                <div class="meta-row">$metaChips</div>
              </div>
              <div class="deliver">
                <a class="download" href="/download.zip" download>$iconDownload<span>下载完整制片包 (.zip)</span><span class="size-tag">$sizeLabel</span></a>
                ${if (includeManifest) "<a class=\"ghost-link\" href=\"/manifest.json\">$iconJson<span>场次清单 (JSON)</span></a>" else ""}
              </div>
            </header>
            $body
            <footer class="foot">
              <span>LensStage 造景台 · 局域网直传制片包</span>
              <span>剧照、3D 白模、10Hz 运镜轨迹与即梦/可灵/Veo 提示词均已就绪</span>
            </footer>
            </main>
            <div id="lightbox" hidden role="dialog" aria-modal="true" aria-label="剧照放大预览">
              <img id="lb-img" src="" alt="放大预览">
              <div class="lb-bar">
                <span id="lb-caption"></span>
                <a id="lb-dl" class="chip" href="#" download>↓ 保存原图</a>
                <button type="button" class="lb-close" id="lb-close">关闭</button>
              </div>
            </div>
            <output id="toast" aria-live="polite" hidden></output>
            <script>
            let toastTimer;
            function showToast(msg) {
              const toast = document.getElementById('toast');
              toast.textContent = msg;
              toast.hidden = false;
              clearTimeout(toastTimer);
              toastTimer = setTimeout(() => { toast.hidden = true; }, 2300);
            }
            function readPrompts(card) {
              return JSON.parse(card.querySelector('script[type="application/json"]').textContent);
            }
            function selectLang(card, lang) {
              const prompts = readPrompts(card);
              const box = card.querySelector('.prompt-preview');
              if (box) box.textContent = prompts[lang] || '';
              card.querySelectorAll('.lang-tab').forEach((tab) => {
                tab.classList.toggle('active', tab.dataset.lang === lang);
              });
            }
            const lb = document.getElementById('lightbox');
            const lbImg = document.getElementById('lb-img');
            const lbCaption = document.getElementById('lb-caption');
            const lbDl = document.getElementById('lb-dl');
            function openLightbox(src, caption) {
              lbImg.src = src;
              lbCaption.textContent = caption;
              lbDl.href = src;
              lb.hidden = false;
            }
            document.getElementById('lb-close').addEventListener('click', () => { lb.hidden = true; });
            lb.addEventListener('click', (e) => { if (e.target === lb) lb.hidden = true; });
            document.addEventListener('keydown', (e) => { if (e.key === 'Escape') lb.hidden = true; });

            document.addEventListener('click', async (event) => {
              const filterBtn = event.target.closest('[data-filter]');
              if (filterBtn) {
                const mode = filterBtn.dataset.filter;
                document.querySelectorAll('[data-filter]').forEach((b) => b.classList.toggle('active', b === filterBtn));
                document.querySelectorAll('article.shot-card').forEach((card) => {
                  card.hidden = mode === 'starred' && card.dataset.starred !== 'true';
                });
                return;
              }
              const thumb = event.target.closest('.thumb-btn');
              if (thumb) {
                const card = thumb.closest('article.shot-card');
                card.querySelectorAll('.thumb-btn').forEach((b) => b.classList.toggle('active', b === thumb));
                const heroImg = card.querySelector('.hero-img');
                const heroVideo = card.querySelector('.hero-video');
                const viewPill = card.querySelector('.view-pill');
                const zoomBtn = card.querySelector('.zoom-btn');
                if (viewPill) viewPill.textContent = thumb.dataset.label || '';
                if (thumb.dataset.kind === 'video' && heroVideo) {
                  if (heroImg) heroImg.hidden = true;
                  heroVideo.hidden = false;
                  if (zoomBtn) zoomBtn.hidden = true;
                } else if (heroImg) {
                  if (heroVideo) { heroVideo.pause(); heroVideo.hidden = true; }
                  heroImg.src = thumb.dataset.src;
                  heroImg.alt = thumb.dataset.label || '';
                  heroImg.hidden = false;
                  if (zoomBtn) zoomBtn.hidden = false;
                }
                return;
              }
              const zoomTrigger = event.target.closest('.zoom-btn, .hero-img');
              if (zoomTrigger) {
                const card = zoomTrigger.closest('article.shot-card');
                const heroImg = card && card.querySelector('.hero-img');
                if (heroImg && !heroImg.hidden && heroImg.src) {
                  const num = card.querySelector('.shot-num')?.textContent || '';
                  const label = card.querySelector('.view-pill')?.textContent || '';
                  openLightbox(heroImg.src, [num, label].filter(Boolean).join(' · '));
                }
                return;
              }
              const langTab = event.target.closest('.lang-tab');
              if (langTab) {
                selectLang(langTab.closest('article.shot-card'), langTab.dataset.lang);
                return;
              }
              const preview = event.target.closest('.prompt-preview');
              if (preview) {
                preview.classList.toggle('expanded');
                return;
              }
              const button = event.target.closest('[data-copy]');
              if (!button) return;
              const card = button.closest('article');
              const lang = button.dataset.copy;
              selectLang(card, lang);
              const text = readPrompts(card)[lang];
              let copied = false;
              try {
                await navigator.clipboard.writeText(text);
                copied = true;
              } catch {
                const field = document.createElement('textarea');
                field.value = text;
                field.style.cssText = 'position:fixed;left:-9999px;top:0';
                document.body.append(field);
                field.select();
                try { copied = document.execCommand('copy'); } catch {}
                field.remove();
                button.focus();
              }
              if (copied) {
                const labelEl = button.querySelector('span') || button;
                const original = labelEl.dataset.label || labelEl.textContent;
                labelEl.dataset.label = original;
                button.classList.add('copied');
                labelEl.textContent = '已复制到剪贴板 ✓';
                setTimeout(() => {
                  button.classList.remove('copied');
                  labelEl.textContent = original;
                }, 1700);
              }
              showToast(copied ? '提示词已复制 ✓' : '请点击下方下载提示词文件');
            });
            </script>
            </html>
        """.trimIndent()
    }

    private fun shotCard(shot: LanShotDetail): String = buildString {
        fun asset(path: String) = htmlEscape(URI(null, null, "/files/$path", null).toASCIIString())
        val iconCopy = "<svg class=\"ic\" viewBox=\"0 0 16 16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.6\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><rect x=\"5.5\" y=\"5.5\" width=\"8\" height=\"8\" rx=\"1.8\"/><path d=\"M10.5 5.5V3.8A1.3 1.3 0 0 0 9.2 2.5H3.8A1.3 1.3 0 0 0 2.5 3.8v5.4a1.3 1.3 0 0 0 1.3 1.3h1.7\"/></svg>"
        val iconZoom = "<svg class=\"ic\" viewBox=\"0 0 16 16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.6\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M9.5 2.5h4v4M6.5 13.5h-4v-4M13.5 2.5 9.2 6.8M2.5 13.5l4.3-4.3\"/></svg>"
        val iconChipDl = "<svg class=\"ic\" viewBox=\"0 0 16 16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.6\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M8 3v6.8m0 0L5.3 7.1M8 9.8l2.7-2.7M3 12.8h10\"/></svg>"

        val startIsStill = shot.previewRelPath != null && shot.previewRelPath != shot.startGuideRelPath
        val endIsStill = shot.endPreviewRelPath != null && shot.endPreviewRelPath != shot.endGuideRelPath
        val startLabel = if (startIsStill) "首帧剧照" else "首帧白模"
        val endLabel = if (endIsStill) "尾帧剧照" else "尾帧白模"

        data class ViewItem(val kind: String, val path: String, val label: String)
        val views = mutableListOf<ViewItem>()
        shot.previewRelPath?.let { views += ViewItem("image", it, startLabel) }
        shot.endPreviewRelPath?.let { views += ViewItem("image", it, endLabel) }
        shot.startGuideRelPath?.takeUnless { it == shot.previewRelPath }?.let { views += ViewItem("image", it, "首帧白模") }
        shot.endGuideRelPath?.takeUnless { it == shot.endPreviewRelPath }?.let { views += ViewItem("image", it, "尾帧白模") }
        shot.videoRelPath?.let { views += ViewItem("video", it, "动态成片") }

        val sequence = String.format(Locale.ROOT, "%02d", shot.sequence)
        val stageClass = if (shot.aspect == "2.39:1") "scope" else "wide"
        val primaryImg = shot.previewRelPath ?: shot.endPreviewRelPath
        val initialLabel = views.firstOrNull { it.kind == "image" }?.label ?: if (shot.videoRelPath != null) "动态成片" else "预览"

        append("<article class=\"shot-card\" data-starred=\"${shot.starred}\">")
        append("<div class=\"stage\"><div class=\"stage-media $stageClass\">")
        if (primaryImg != null) {
            append("<img class=\"hero-img\" loading=\"lazy\" src=\"${asset(primaryImg)}\" alt=\"#$sequence $initialLabel\">")
        }
        shot.videoRelPath?.let { path ->
            val poster = shot.previewRelPath?.let { " poster=\"${asset(it)}\"" }.orEmpty()
            val hidden = if (primaryImg != null) " hidden" else ""
            append("<video class=\"hero-video\" controls playsinline preload=\"metadata\" src=\"${asset(path)}\"$poster aria-label=\"动态视频\"$hidden></video>")
        }
        append("<div class=\"hud-tl\"><span class=\"slate-badge\"><span class=\"shot-num\">#$sequence</span>")
        append("<span class=\"spec-sep\">·</span><span class=\"spec\">${shot.focal} mm</span>")
        append("<span class=\"spec-sep\">·</span><span class=\"spec\">${htmlEscape(shot.aspect)}</span>")
        if (shot.starred) append("<span class=\"star-dot\" title=\"已星标\">★</span>")
        append("</span></div>")
        append("<div class=\"hud-tr\"><span class=\"view-pill\">$initialLabel</span>")
        if (primaryImg != null) {
            append("<button type=\"button\" class=\"zoom-btn\" title=\"放大查看\" aria-label=\"放大查看\">$iconZoom</button>")
        }
        append("</div></div>")

        if (views.size > 1) {
            append("<div class=\"filmstrip\" role=\"tablist\" aria-label=\"切换机位画面\">")
            views.forEachIndexed { idx, item ->
                val active = if (idx == 0) " active" else ""
                if (idx == 1 && shot.previewRelPath != null && shot.endPreviewRelPath != null) {
                    append("<span class=\"thumb-arrow\" aria-hidden=\"true\">→</span>")
                }
                append("<button type=\"button\" class=\"thumb-btn$active\" data-kind=\"${item.kind}\" data-src=\"${asset(item.path)}\" data-label=\"${item.label}\">")
                if (item.kind == "video") {
                    append("<span class=\"thumb-badge\">▶ MP4</span><span>${item.label}</span>")
                } else {
                    append("<img loading=\"lazy\" src=\"${asset(item.path)}\" alt=\"${item.label}\"><span>${item.label}</span>")
                }
                append("</button>")
            }
            append("</div>")
        }
        append("</div>")

        append("<div class=\"info\">")
        append("<div class=\"meta-line\"><span class=\"motion-tag\"><span class=\"motion-dot\"></span>${htmlEscape(shot.motion)}</span></div>")
        if (shot.actionPrompt.isNotBlank()) {
            append("<p class=\"action-note\"><strong>表演调度</strong>${htmlEscape(shot.actionPrompt)}</p>")
        }
        val payload = JSONObject().put("zh", shot.promptZh).put("en", shot.promptEn).toString().replace("<", "\\u003C")
        append("<script type=\"application/json\">$payload</script>")
        append("<div class=\"prompt-box\">")
        append("<div class=\"prompt-head\"><span class=\"prompt-title\">视频生成提示词 · 点击文字可展开全文</span>")
        append("<div class=\"lang-tabs\"><button type=\"button\" class=\"lang-tab active\" data-lang=\"zh\">中文</button><button type=\"button\" class=\"lang-tab\" data-lang=\"en\">EN</button></div></div>")
        append("<p class=\"prompt-preview\" title=\"点击展开或收起全文\">${htmlEscape(shot.promptZh)}</p>")
        append("<div class=\"copy-actions\">")
        append("<button type=\"button\" class=\"copy-btn primary-copy\" data-copy=\"zh\">$iconCopy<span>复制中文提示词 (即梦/可灵)</span></button>")
        append("<button type=\"button\" class=\"copy-btn\" data-copy=\"en\">$iconCopy<span>复制英文提示词 (Veo/Runway)</span></button>")
        append("</div></div>")

        fun fileChip(path: String?, label: String) {
            if (path != null) append("<a class=\"chip\" href=\"${asset(path)}\" download>$iconChipDl<span>$label</span></a>")
        }
        append("<div class=\"assets\"><span class=\"assets-label\">单镜素材下载</span><div class=\"file-links\">")
        fileChip(shot.previewRelPath, startLabel)
        fileChip(shot.startGuideRelPath?.takeUnless { it == shot.previewRelPath }, "首帧白模")
        fileChip(shot.endPreviewRelPath, endLabel)
        fileChip(shot.endGuideRelPath?.takeUnless { it == shot.endPreviewRelPath }, "尾帧白模")
        fileChip(shot.videoRelPath, "成片 MP4")
        fileChip(shot.motionJsonRelPath, "运镜轨迹 JSON")
        fileChip(shot.promptFileRelPath, "提示词 TXT")
        append("</div></div></div></article>")
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

internal fun discoverLanIpv4(): String = runCatching {
    val addresses = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback }
        .sortedByDescending { it.name.startsWith("wlan", ignoreCase = true) }
        .flatMap { it.inetAddresses.toList().filterIsInstance<Inet4Address>() }
        .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress || it.isAnyLocalAddress || it.isMulticastAddress }
    (addresses.firstOrNull { it.isSiteLocalAddress } ?: addresses.firstOrNull())?.hostAddress
}.getOrNull() ?: "127.0.0.1"
