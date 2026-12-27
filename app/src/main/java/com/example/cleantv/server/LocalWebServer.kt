package com.example.cleantv.server

import com.example.cleantv.data.EpgRepository
import com.example.cleantv.data.PlaylistRepository
import com.example.cleantv.data.PresetPlaylists
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Lightweight, zero-dependency local HTTP server running inside the Android TV app.
 * Lets the user upload or update their own legal M3U/M3U8 playlist from a phone/PC browser
 * on the same Wi-Fi without needing Termux or any external server app.
 */
class LocalWebServer(
    private val repository: PlaylistRepository,
    private val epgRepository: EpgRepository,
    val port: Int = 8080,
    private val onPlaylistChanged: () -> Unit
) {
    private val random = SecureRandom()
    val pin: String = "%04d".format(random.nextInt(10_000))

    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(): Boolean {
        if (running) return true
        return try {
            val socket = ServerSocket(port)
            socket.reuseAddress = true
            serverSocket = socket
            running = true
            executor.execute { acceptLoop(socket) }
            true
        } catch (_: Exception) {
            running = false
            false
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        scope.cancel()
        executor.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            executor.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()

            val headerBytes = readUntilHeadersEnd(input) ?: return
            val headerText = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return

            val requestParts = lines[0].split(" ")
            if (requestParts.size < 2) {
                writeJson(output, 400, """{"ok":false,"error":"Malformed request"}""")
                return
            }

            val method = requestParts[0].uppercase()
            val fullTarget = requestParts[1]
            val path = fullTarget.substringBefore('?')
            val query = parseQuery(fullTarget.substringAfter('?', ""))

            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] =
                        lines[i].substring(idx + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeJson(output, 413, """{"ok":false,"error":"Request body too large (max 5 MB)"}""")
                return
            }

            val bodyBytes = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
            val bodyText = bodyBytes.toString(Charsets.UTF_8)

            val providedPin = headers["x-pin"] ?: query["pin"]

            when {
                method == "GET" && path == "/" -> {
                    writeHtml(output, 200, buildDashboardHtml())
                }

                method == "GET" && path == "/api/status" -> {
                    val channels = repository.getChannels()
                    val json = JSONObject().apply {
                        put("ok", true)
                        put("channelCount", channels.size)
                        put("epgChannelCount", epgRepository.getEpgChannelCount())
                        put("epgMatchedCount", epgRepository.countMatchedChannels(channels))
                        put("epgUrl", epgRepository.getEpgUrl())
                        put("epgError", epgRepository.getLastError())
                        put("lastUpdated", repository.getLastUpdatedMillis())
                        put("sourceConfigured", repository.getSourceUrl().isNotBlank())
                        put("epgConfigured", epgRepository.getEpgUrl().isNotBlank())
                    }
                    writeJson(output, 200, json.toString())
                }

                method == "GET" && path == "/playlist.m3u" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    val text = repository.readSavedPlaylistText()
                    if (text.isBlank()) {
                        writeText(output, 404, "No playlist saved yet", "text/plain; charset=utf-8")
                    } else {
                        writeText(output, 200, text, "audio/x-mpegurl; charset=utf-8")
                    }
                }

                method == "POST" && path == "/api/playlist-url" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    val url = runCatching { JSONObject(bodyText).optString("url", "") }.getOrDefault("")
                    val result = kotlinx.coroutines.runBlocking { repository.saveFromUrl(url) }
                    result.fold(
                        onSuccess = { list ->
                            scope.launch(Dispatchers.Main) { onPlaylistChanged() }
                            val resp = JSONObject().put("ok", true).put("channelCount", list.size)
                            writeJson(output, 200, resp.toString())
                        },
                        onFailure = { err ->
                            val resp = JSONObject()
                                .put("ok", false)
                                .put("error", err.message ?: "Failed to load playlist URL")
                            writeJson(output, 400, resp.toString())
                        }
                    )
                }

                method == "POST" && path == "/api/playlist-text" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    val text = runCatching { JSONObject(bodyText).optString("content", "") }.getOrDefault("")
                    val result = kotlinx.coroutines.runBlocking { repository.saveFromText(text, "uploaded") }
                    result.fold(
                        onSuccess = { list ->
                            scope.launch(Dispatchers.Main) { onPlaylistChanged() }
                            val resp = JSONObject().put("ok", true).put("channelCount", list.size)
                            writeJson(output, 200, resp.toString())
                        },
                        onFailure = { err ->
                            val resp = JSONObject()
                                .put("ok", false)
                                .put("error", err.message ?: "Invalid playlist content")
                            writeJson(output, 400, resp.toString())
                        }
                    )
                }

                method == "POST" && path == "/api/refresh" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    val result = kotlinx.coroutines.runBlocking { repository.refreshFromSavedUrl() }
                    result.fold(
                        onSuccess = { list ->
                            scope.launch(Dispatchers.Main) { onPlaylistChanged() }
                            val resp = JSONObject().put("ok", true).put("channelCount", list.size)
                            writeJson(output, 200, resp.toString())
                        },
                        onFailure = { err ->
                            val resp = JSONObject()
                                .put("ok", false)
                                .put("error", err.message ?: "Refresh failed")
                            writeJson(output, 400, resp.toString())
                        }
                    )
                }

                method == "POST" && path == "/api/load-hindi" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    val result = kotlinx.coroutines.runBlocking {
                        repository.saveFromUrl(PresetPlaylists.HINDI.url)
                    }
                    result.fold(
                        onSuccess = { list ->
                            scope.launch(Dispatchers.Main) { onPlaylistChanged() }
                            val resp = JSONObject().put("ok", true).put("channelCount", list.size)
                            writeJson(output, 200, resp.toString())
                        },
                        onFailure = { err ->
                            val resp = JSONObject()
                                .put("ok", false)
                                .put("error", err.message ?: "Failed to load Hindi playlist")
                            writeJson(output, 400, resp.toString())
                        }
                    )
                }

                method == "POST" && path == "/api/epg-url" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    val url = runCatching { JSONObject(bodyText).optString("url", "") }.getOrDefault("")
                    val result = kotlinx.coroutines.runBlocking { epgRepository.loadFromUrl(url) }
                    result.fold(
                        onSuccess = { count ->
                            val matched = epgRepository.countMatchedChannels(repository.getChannels())
                            scope.launch(Dispatchers.Main) { onPlaylistChanged() }
                            val resp = JSONObject()
                                .put("ok", true)
                                .put("epgChannelCount", count)
                                .put("epgMatchedCount", matched)
                            writeJson(output, 200, resp.toString())
                        },
                        onFailure = { err ->
                            val resp = JSONObject()
                                .put("ok", false)
                                .put("error", err.message ?: "Failed to load EPG XMLTV URL")
                            writeJson(output, 400, resp.toString())
                        }
                    )
                }

                method == "POST" && path == "/api/load-epg-preset" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    val presetKey = runCatching { JSONObject(bodyText).optString("preset", "in1") }.getOrDefault("in1")
                    val presetUrl = when (presetKey) {
                        "ganesh" -> PresetPlaylists.HINDI_EPG_FALLBACK.url
                        "mitthu" -> PresetPlaylists.HINDI_EPG_ALT.url
                        else -> PresetPlaylists.HINDI_EPG.url
                    }
                    val result = kotlinx.coroutines.runBlocking { epgRepository.loadFromUrl(presetUrl) }
                    result.fold(
                        onSuccess = { count ->
                            val matched = epgRepository.countMatchedChannels(repository.getChannels())
                            scope.launch(Dispatchers.Main) { onPlaylistChanged() }
                            val resp = JSONObject()
                                .put("ok", true)
                                .put("epgChannelCount", count)
                                .put("epgMatchedCount", matched)
                                .put("epgUrl", presetUrl)
                            writeJson(output, 200, resp.toString())
                        },
                        onFailure = { err ->
                            val resp = JSONObject()
                                .put("ok", false)
                                .put("error", err.message ?: "Failed to load India EPG preset")
                            writeJson(output, 400, resp.toString())
                        }
                    )
                }

                method == "POST" && path == "/api/clear" -> {
                    if (!isPinValid(providedPin)) {
                        writeJson(output, 403, """{"ok":false,"error":"Invalid PIN"}""")
                        return
                    }
                    kotlinx.coroutines.runBlocking {
                        repository.clearPlaylist()
                        epgRepository.clear()
                    }
                    scope.launch(Dispatchers.Main) { onPlaylistChanged() }
                    writeJson(output, 200, """{"ok":true,"channelCount":0,"epgChannelCount":0}""")
                }

                else -> {
                    writeJson(output, 404, """{"ok":false,"error":"Not found"}""")
                }
            }
        }
    }

    private fun isPinValid(candidate: String?): Boolean {
        if (candidate == null || candidate.length != pin.length) return false
        var diff = 0
        for (i in pin.indices) {
            diff = diff or (pin[i].code xor candidate[i].code)
        }
        return diff == 0
    }

    private fun readUntilHeadersEnd(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        val target = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (out.size() < 16_384) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            if (b.toByte() == target[matched]) {
                matched++
                if (matched == 4) return out.toByteArray()
            } else {
                matched = if (b.toByte() == target[0]) 1 else 0
            }
        }
        return null
    }

    private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buf, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        query.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun writeHtml(out: OutputStream, status: Int, html: String) {
        writeText(out, status, html, "text/html; charset=utf-8")
    }

    private fun writeJson(out: OutputStream, status: Int, json: String) {
        writeText(out, status, json, "application/json; charset=utf-8")
    }

    private fun writeText(out: OutputStream, status: Int, body: String, contentType: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun buildDashboardHtml(): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1" />
          <title>Clean TV Player - Local Setup</title>
          <style>
            * { box-sizing: border-box; }
            body {
              margin: 0; font-family: system-ui, -apple-system, sans-serif;
              background: #0f172a; color: #e2e8f0; padding: 20px;
            }
            .wrap { max-width: 680px; margin: 0 auto; }
            h1 { margin: 0 0 6px; font-size: 24px; color: #38bdf8; }
            .sub { color: #94a3b8; font-size: 14px; margin-bottom: 18px; }
            .card {
              background: #1e293b; border: 1px solid #334155; border-radius: 14px;
              padding: 16px; margin-bottom: 14px;
            }
            label { display: block; font-size: 13px; color: #cbd5e1; margin-bottom: 6px; font-weight: 600; }
            input, textarea {
              width: 100%; background: #0f172a; color: #f8fafc;
              border: 1px solid #475569; border-radius: 10px; padding: 10px 12px; font-size: 14px;
            }
            textarea { min-height: 150px; font-family: ui-monospace, monospace; font-size: 12px; }
            .row { display: flex; gap: 10px; margin-top: 10px; flex-wrap: wrap; }
            button {
              background: #0284c7; color: #fff; border: 0; border-radius: 10px;
              padding: 10px 16px; font-weight: 600; cursor: pointer; font-size: 14px;
            }
            button.secondary { background: #334155; }
            button.danger { background: #dc2626; }
            #msg { margin-top: 10px; font-size: 14px; min-height: 20px; color: #38bdf8; }
            .status { font-size: 14px; color: #a7f3d0; }
          </style>
        </head>
        <body>
          <div class="wrap">
            <h1>Clean TV Player</h1>
            <div class="sub">Inbuilt Local Playlist Manager — no Termux required. Enter the 4-digit PIN shown on your TV.</div>

            <div class="card">
              <div class="status" id="statusText">Loading status...</div>
            </div>

            <div class="card">
              <label for="pin">TV Pairing PIN (4 digits)</label>
              <input id="pin" maxlength="4" inputmode="numeric" placeholder="e.g. 4821" />
            </div>

            <div class="card">
              <label>Quick Preset (iptv-org Hindi)</label>
              <div class="row">
                <button onclick="loadHindi()">Load iptv-org Hindi Playlist</button>
              </div>
            </div>

            <div class="card">
              <label for="url">Load Custom Playlist URL (legal M3U / M3U8)</label>
              <input id="url" type="url" placeholder="https://iptv-org.github.io/iptv/languages/hin.m3u" />
              <div class="row">
                <button onclick="saveUrl()">Save & Load URL</button>
                <button class="secondary" onclick="refreshSaved()">Refresh Saved URL</button>
              </div>
            </div>

            <div class="card">
              <label for="epgUrl">EPG Guide URL (XMLTV .xml / .xml.gz)</label>
              <input id="epgUrl" type="url" placeholder="https://epgshare01.online/epgshare01/epg_ripper_IN1.xml.gz" />
              <div class="row">
                <button onclick="saveEpgUrl()">Save & Load EPG</button>
                <button class="secondary" onclick="loadEpgPreset('in1')">IN1 EPG (Best)</button>
                <button class="secondary" onclick="loadEpgPreset('ganesh')">Ganesh EPG</button>
                <button class="secondary" onclick="loadEpgPreset('mitthu')">Mitthu AIO</button>
              </div>
            </div>

            <div class="card">
              <label for="content">Or Paste / Upload M3U Content</label>
              <input id="fileInput" type="file" accept=".m3u,.m3u8,.txt" onchange="loadFile(event)" style="margin-bottom:8px;" />
              <textarea id="content" placeholder="#EXTM3U&#10;#EXTINF:-1 group-title=&quot;News&quot;,Sample Channel&#10;https://example.com/live.m3u8"></textarea>
              <div class="row">
                <button onclick="saveText()">Save M3U to TV</button>
                <button class="danger" onclick="clearAll()">Clear Playlist</button>
              </div>
            </div>

            <div id="msg"></div>
          </div>

          <script>
            function setMsg(text, ok) {
              const el = document.getElementById('msg');
              el.textContent = text;
              el.style.color = ok ? '#4ade80' : '#f87171';
            }

            function getPin() {
              return document.getElementById('pin').value.trim();
            }

            async function loadStatus() {
              try {
                const r = await fetch('/api/status');
                const d = await r.json();
                document.getElementById('statusText').textContent =
                  'Channels on TV: ' + d.channelCount +
                  '  |  EPG matched: ' + (d.epgMatchedCount || 0) + ' / ' + (d.epgChannelCount || 0) + ' total' +
                  (d.sourceConfigured ? ' (playlist saved)' : ' (empty)');
                if (d.epgUrl && !document.getElementById('epgUrl').value) {
                  document.getElementById('epgUrl').value = d.epgUrl;
                }
              } catch (e) {
                document.getElementById('statusText').textContent = 'Could not fetch TV status';
              }
            }

            async function postJson(path, payload) {
              const pin = getPin();
              if (!pin) { setMsg('Please enter the 4-digit PIN shown on TV.', false); return; }
              try {
                const r = await fetch(path, {
                  method: 'POST',
                  headers: { 'Content-Type': 'application/json', 'X-PIN': pin },
                  body: JSON.stringify(payload || {})
                });
                const d = await r.json();
                if (d.ok) {
                  const info = d.epgChannelCount !== undefined
                    ? ('EPG loaded: ' + (d.epgMatchedCount || 0) + ' TV channels matched (' + d.epgChannelCount + ' total in feed)')
                    : ('Channels on TV: ' + d.channelCount);
                  setMsg('Success! ' + info, true);
                  loadStatus();
                } else {
                  setMsg(d.error || 'Request failed', false);
                }
              } catch (e) {
                setMsg('Connection error: ' + e.message, false);
              }
            }

            function loadHindi() {
              postJson('/api/load-hindi', {});
            }

            function saveEpgUrl() {
              postJson('/api/epg-url', { url: document.getElementById('epgUrl').value.trim() });
            }

            function loadEpgPreset(preset) {
              postJson('/api/load-epg-preset', { preset });
            }

            function saveUrl() {
              postJson('/api/playlist-url', { url: document.getElementById('url').value.trim() });
            }

            function saveText() {
              postJson('/api/playlist-text', { content: document.getElementById('content').value });
            }

            function refreshSaved() {
              postJson('/api/refresh', {});
            }

            function clearAll() {
              if (confirm('Clear saved playlist from TV?')) postJson('/api/clear', {});
            }

            function loadFile(evt) {
              const file = evt.target.files && evt.target.files[0];
              if (!file) return;
              const reader = new FileReader();
              reader.onload = () => { document.getElementById('content').value = reader.result || ''; };
              reader.readAsText(file);
            }

            loadStatus();
          </script>
        </body>
        </html>
    """.trimIndent()

    companion object {
        private const val MAX_BODY_BYTES = 5 * 1024 * 1024

        fun getLanIpAddress(): String {
            return runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    for (addr in intf.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (addr.isSiteLocalAddress) return ip
                        }
                    }
                }
                "127.0.0.1"
            }.getOrDefault("127.0.0.1")
        }
    }
}
