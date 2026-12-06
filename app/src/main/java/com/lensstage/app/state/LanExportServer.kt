package com.lensstage.app.state

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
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
) : AutoCloseable {
    private val page = downloadPage(title, shots, manifest?.isFile == true).toByteArray()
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
        while (header.isNotEmpty() && count++ < 64) header = input.readHttpLine() ?: return
        if (header.isNotEmpty()) return
        val output = client.getOutputStream().buffered()
        val headOnly = request[0] == "HEAD"
        when {
            request[0] != "GET" && !headOnly ->
                output.reply("405 Method Not Allowed", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            else -> when (request[1].substringBefore('?')) {
                "/" -> output.reply("200 OK", "text/html; charset=utf-8", page, headOnly)
                "/download.zip" -> {
                    val filename = zip.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    output.sendFile(zip, "application/zip", headOnly, filename)
                }
                "/manifest.json" -> output.sendFile(manifest, "application/json; charset=utf-8", headOnly)
                else -> output.reply("404 Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            }
        }
        output.flush()
    }

    private fun OutputStream.sendFile(file: File?, type: String, headOnly: Boolean, filename: String? = null) {
        if (file == null || !file.isFile) {
            reply("404 Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        file.inputStream().use { stream ->
            headers("200 OK", type, stream.channel.size(), filename)
            if (!headOnly) stream.copyTo(this)
        }
    }

    private fun OutputStream.reply(status: String, type: String, body: ByteArray, headOnly: Boolean) {
        headers(status, type, body.size.toLong())
        if (!headOnly) write(body)
    }

    private fun OutputStream.headers(status: String, type: String, length: Long, filename: String? = null) {
        val response = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $type\r\nContent-Length: $length\r\n")
            if (filename != null) append("Content-Disposition: attachment; filename=\"$filename\"\r\n")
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

    private fun downloadPage(title: String, shots: List<ExportShotSummary>, includeManifest: Boolean): String {
        val rows = shots.joinToString("\n") { shot ->
            "<tr><th scope=\"row\">镜头 ${shot.number}</th><td>${shot.focal} mm</td><td>${shot.aspect}</td><td>${htmlEscape(shot.motion)}</td></tr>"
        }
        return """
            <!doctype html>
            <html lang="zh-CN">
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>${htmlEscape(title)} · LensStage</title>
            <style>
            :root { color-scheme: dark; background: #101012; color: #f5f5f7; font: 16px/1.55 "Trebuchet MS", sans-serif; }
            body { margin: 0; } main { max-width: 730px; margin: auto; padding: clamp(20px,6vw,70px); }
            header { border-top: 5px solid #f5f5f7; padding-top: 24px; }
            h1 { font-size: clamp(28px,6vw,50px); line-height: 1.15; margin: 0; overflow-wrap: anywhere; }
            p { color: #bcbcc2; } a { color: inherit; text-underline-offset: 3px; }
            .download { display: inline-block; padding: 12px 18px; color: #101012; background: #f5f5f7; font-weight: bold; text-decoration: none; }
            .download:hover { background: #d6d6da; }
            table { margin: 36px 0 20px; width: 100%; border-collapse: collapse; text-align: left; font-variant-numeric: tabular-nums; }
            th, td { border-bottom: 1px solid #3f3f45; padding: 9px 7px; vertical-align: top; }
            thead { background: #232326; }
            </style>
            <main>
            <header><h1>${htmlEscape(title)}</h1><p>LensStage 制片包 · ${shots.size} 镜</p></header>
            <a class="download" href="/download.zip" download>下载完整制片包 (.zip)</a>
            <table><thead><tr><th>镜头</th><th>焦段</th><th>画幅</th><th>运镜</th></tr></thead><tbody>$rows</tbody></table>
            ${if (includeManifest) "<a href=\"/manifest.json\">场次清单 (JSON)</a>" else ""}
            </main>
            </html>
        """.trimIndent()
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
