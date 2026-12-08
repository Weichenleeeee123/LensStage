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
        val body = if (details.isEmpty())
            "<table><thead><tr><th>镜头</th><th>焦段</th><th>画幅</th><th>运镜</th></tr></thead><tbody>$rows</tbody></table>"
        else details.joinToString("\n", "<section class=\"shots\" aria-label=\"分镜\">", "</section>", transform = ::shotCard)
        return """
            <!doctype html>
            <html lang="zh-CN">
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>${htmlEscape(title)} · LensStage</title>
            <style>
            :root { color-scheme: dark; background: #121310; color: #f4eee3; font: 16px/1.55 "Trebuchet MS","Microsoft YaHei",sans-serif; --line: #3b3932; --amber: #f4c475; }
            body { margin: 0; background: radial-gradient(ellipse at top left, #2d261b, transparent 46rem); }
            main { max-width: 1120px; margin: auto; padding: clamp(20px,5vw,64px); }
            header { border-top: 4px solid var(--amber); padding: 24px 0; margin-bottom: 28px; border-bottom: 1px solid var(--line); }
            h1 { font: 700 clamp(28px,6vw,64px)/1.15 Georgia,"Songti SC",serif; margin: 0; overflow-wrap: anywhere; }
            p, figcaption { color: #c4bbae; overflow-wrap: anywhere; } a { color: inherit; text-underline-offset: 4px; }
            .deliver, .file-links, .copy-actions { display: flex; flex-wrap: wrap; align-items: center; gap: .6rem 1rem; }
            .download, button { padding: 10px 14px; min-height: 44px; box-sizing: border-box; background: var(--amber); color: #17140e; font-weight: bold; text-decoration: none; }
            a:hover { color: var(--amber); } .download:hover { background: #fae1a9; color: #17140e; }
            .shots { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 390px), 1fr)); gap: 24px; }
            article { min-width: 0; border: 1px solid var(--line); background: #1b1c17; }
            .info { padding: 18px; } h2 { margin: 0; font-size: 1rem; font-variant-numeric: tabular-nums; }
            h2 strong { color: var(--amber); margin-right: 10px; font: 700 1.35rem Georgia,serif; }
            .media { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%,150px),1fr)); background: #0b0c09; gap: 2px; }
            video, img { display: block; width: 100%; aspect-ratio: 16/9; object-fit: contain; background: #0b0c09; }
            video { grid-column: 1/-1; } figure { margin: 0; } figcaption { font-size: .8rem; padding: 3px 10px; }
            button { font: inherit; cursor: pointer; background: transparent; color: var(--amber); border: 1px solid #77644a; }
            button:hover { background: #30281c; } .file-links { font-size: .875rem; margin-top: 14px; }
            #toast { position: fixed; bottom: 20px; inset-inline-end: 20px; padding: 8px 14px; background: var(--amber); color: #17140e; }
            table { margin: 36px 0 20px; width: 100%; border-collapse: collapse; text-align: left; font-variant-numeric: tabular-nums; }
            th, td { border-bottom: 1px solid #3f3f45; padding: 9px 7px; vertical-align: top; }
            thead { background: #232326; }
            </style>
            <main>
            <header><h1>${htmlEscape(title)}</h1><p>LensStage 制片包 · ${shots.size} 镜</p>
            <div class="deliver"><a class="download" href="/download.zip" download>下载完整制片包 (.zip)</a>
            ${if (includeManifest) "<a href=\"/manifest.json\">场次清单 (JSON)</a>" else ""}</div></header>
            $body
            </main>
            <output id="toast" aria-live="polite" hidden></output>
            <script>
            let toastTimer;
            document.addEventListener('click', async (event) => {
              const button = event.target.closest('[data-copy]');
              if (!button) return;
              const text = JSON.parse(button.closest('article').querySelector('script[type="application/json"]').textContent)[button.dataset.copy];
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
              const toast = document.getElementById('toast');
              toast.textContent = copied ? '已复制 ✓' : '请下载提示词文件';
              toast.hidden = false;
              clearTimeout(toastTimer);
              toastTimer = setTimeout(() => { toast.hidden = true; }, 2300);
            });
            </script>
            </html>
        """.trimIndent()
    }

    private fun shotCard(shot: LanShotDetail): String = buildString {
        fun asset(path: String) = htmlEscape(URI(null, null, "/files/$path", null).toASCIIString())
        fun preview(path: String?, label: String) {
            if (path != null) append("<figure><img loading=\"lazy\" src=\"${asset(path)}\" alt=\"$label\"><figcaption>$label</figcaption></figure>")
        }
        fun file(path: String?, label: String) {
            if (path != null) append("<a href=\"${asset(path)}\" download>$label</a>")
        }
        append("<article><div class=\"media\">")
        shot.videoRelPath?.let { path ->
            val poster = shot.previewRelPath?.let { " poster=\"${asset(it)}\"" }.orEmpty()
            append("<video controls playsinline preload=\"metadata\" src=\"${asset(path)}\"$poster aria-label=\"动态视频\"></video>")
        }
        preview(shot.previewRelPath, "首帧")
        preview(shot.endPreviewRelPath, "尾帧")
        val sequence = String.format(Locale.ROOT, "%02d", shot.sequence)
        val star = if (shot.starred) " · ★" else ""
        append("</div><div class=\"info\"><h2><strong>#$sequence</strong>${shot.focal} mm · ${htmlEscape(shot.aspect)}$star</h2>")
        append("<p>${htmlEscape(shot.motion)}</p>")
        if (shot.actionPrompt.isNotBlank()) append("<p>${htmlEscape(shot.actionPrompt)}</p>")
        val payload = JSONObject().put("zh", shot.promptZh).put("en", shot.promptEn).toString().replace("<", "\\u003C")
        append("<script type=\"application/json\">$payload</script><div class=\"copy-actions\">")
        append("<button type=\"button\" data-copy=\"zh\">复制中文提示词 (即梦/可灵)</button>")
        append("<button type=\"button\" data-copy=\"en\">复制英文提示词 (Veo/Runway)</button></div>")
        append("<div class=\"file-links\">")
        file(shot.previewRelPath, "首帧")
        file(shot.startGuideRelPath?.takeUnless { it == shot.previewRelPath }, "首帧白模")
        file(shot.endPreviewRelPath, "尾帧")
        file(shot.endGuideRelPath?.takeUnless { it == shot.endPreviewRelPath }, "尾帧白模")
        file(shot.videoRelPath, "视频")
        file(shot.motionJsonRelPath, "运镜轨迹 JSON")
        file(shot.promptFileRelPath, "提示词文件")
        append("</div></div></article>")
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
