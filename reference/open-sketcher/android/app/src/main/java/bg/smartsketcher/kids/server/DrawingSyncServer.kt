package bg.smartsketcher.kids.server

import bg.smartsketcher.kids.drawing.CustomDrawingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * Lightweight local Wi-Fi HTTP endpoint inside the Android app so parents (or our Mac/PC
 * worksheet tools) can dynamically push new drawing sets directly onto the tablet.
 *
 * Endpoints:
 *   GET  /                     -> Browser upload UI
 *   GET  /api/health           -> {"ok": true, "customCount": N}
 *   GET  /api/drawings         -> List custom drawings
 *   POST /api/drawings/vector  -> Upload vector step JSON (cat.json / unicorn.json schema)
 *   POST /api/drawings/steps   -> Upload pre-rendered step pack ({title, category, steps:[{instruction, pngBase64}]})
 *   POST /api/drawings/svg     -> Upload Pastelki SVG ({title, category, svg})
 *   DELETE /api/drawings/{id}  -> Delete a custom drawing
 */
class DrawingSyncServer(
    private val store: CustomDrawingStore,
    private val port: Int = 8765,
    private val onLibraryChanged: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val isRunning: Boolean get() = serverSocket?.isClosed == false

    fun start(): String {
        if (isRunning) return endpointUrl()
        val ss = ServerSocket(port)
        serverSocket = ss
        acceptJob = scope.launch {
            while (isActive && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                launch { handleClient(client) }
            }
        }
        return endpointUrl()
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    fun endpointUrl(): String {
        val ip = detectWifiIpv4() ?: "127.0.0.1"
        return "http://$ip:$port"
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()

            val headerBytes = ByteArrayOutputStream()
            var prev = 0
            var matched = 0
            while (true) {
                val b = input.read()
                if (b == -1) return
                headerBytes.write(b)
                if ((matched == 0 && b == '\r'.code) ||
                    (matched == 1 && b == '\n'.code) ||
                    (matched == 2 && b == '\r'.code) ||
                    (matched == 3 && b == '\n'.code)
                ) {
                    matched++
                    if (matched == 4) break
                } else {
                    matched = if (b == '\r'.code) 1 else 0
                }
                if (headerBytes.size() > 64 * 1024) {
                    writeResponse(out, 413, "application/json", """{"error":"Headers too large"}""")
                    return
                }
                prev = b
            }

            val headerText = headerBytes.toString(Charsets.UTF_8.name())
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty().split(" ")
            if (requestLine.size < 2) return
            val method = requestLine[0].uppercase()
            val path = requestLine[1].substringBefore("?")

            val headers = HashMap<String, String>()
            for (ln in lines.drop(1)) {
                val idx = ln.indexOf(':')
                if (idx > 0) {
                    headers[ln.substring(0, idx).trim().lowercase()] = ln.substring(idx + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength > 12 * 1024 * 1024) {
                writeResponse(out, 413, "application/json", """{"error":"Payload exceeds 12MB limit"}""")
                return
            }

            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val body = String(bodyBytes, 0, readTotal, Charsets.UTF_8)

            try {
                when {
                    method == "OPTIONS" -> {
                        writeResponse(out, 204, "text/plain", "")
                    }
                    method == "GET" && path == "/" -> {
                        writeResponse(out, 200, "text/html; charset=utf-8", UPLOAD_HTML)
                    }
                    method == "GET" && path == "/api/health" -> {
                        val json = JSONObject()
                            .put("ok", true)
                            .put("app", "SmartSketcherKids")
                            .put("customCount", store.listStoredMeta().size)
                            .toString()
                        writeResponse(out, 200, "application/json", json)
                    }
                    method == "GET" && path == "/api/drawings" -> {
                        val arr = JSONArray()
                        for (m in store.listStoredMeta()) {
                            arr.put(
                                JSONObject()
                                    .put("id", m.id)
                                    .put("title", m.titleBg)
                                    .put("category", m.categoryBg)
                                    .put("steps", m.stepCount)
                                    .put("source", m.source)
                            )
                        }
                        writeResponse(out, 200, "application/json", JSONObject().put("drawings", arr).toString())
                    }
                    method == "POST" && path == "/api/drawings/vector" -> {
                        val parsed = JSONObject(body)
                        val category = parsed.optString("category", "✨ Мои рисунки")
                        val meta = store.saveFromVectorJson(body, categoryBg = category)
                        onLibraryChanged()
                        val resp = JSONObject()
                            .put("ok", true)
                            .put("id", meta.id)
                            .put("title", meta.titleBg)
                            .put("steps", meta.stepCount)
                            .toString()
                        writeResponse(out, 201, "application/json", resp)
                    }
                    method == "POST" && path == "/api/drawings/steps" -> {
                        val meta = store.saveFromBase64StepsPayload(body)
                        onLibraryChanged()
                        val resp = JSONObject()
                            .put("ok", true)
                            .put("id", meta.id)
                            .put("title", meta.titleBg)
                            .put("steps", meta.stepCount)
                            .toString()
                        writeResponse(out, 201, "application/json", resp)
                    }
                    method == "POST" && path == "/api/drawings/svg" -> {
                        val parsed = JSONObject(body)
                        val title = parsed.optString("title", "SVG Рисунка")
                        val category = parsed.optString("category", "✨ Мои рисунки")
                        val svg = parsed.getString("svg")
                        val meta = store.saveFromSvg(title, svg, categoryBg = category)
                        onLibraryChanged()
                        val resp = JSONObject()
                            .put("ok", true)
                            .put("id", meta.id)
                            .put("title", meta.titleBg)
                            .put("steps", meta.stepCount)
                            .toString()
                        writeResponse(out, 201, "application/json", resp)
                    }
                    method == "DELETE" && path.startsWith("/api/drawings/") -> {
                        val id = path.removePrefix("/api/drawings/").trim()
                        val deleted = store.delete(id)
                        if (deleted) onLibraryChanged()
                        val status = if (deleted) 200 else 404
                        writeResponse(out, status, "application/json", JSONObject().put("deleted", deleted).toString())
                    }
                    else -> {
                        writeResponse(out, 404, "application/json", """{"error":"Not found"}""")
                    }
                }
            } catch (e: Exception) {
                val err = JSONObject().put("error", e.message ?: e.javaClass.simpleName).toString()
                writeResponse(out, 400, "application/json", err)
            }
        }
    }

    private fun writeResponse(out: java.io.OutputStream, status: Int, contentType: String, body: String) {
        val statusText = when (status) {
            200 -> "OK"
            201 -> "Created"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Error"
        }
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(bodyBytes)
        out.flush()
    }

    private fun detectWifiIpv4(): String? {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        for (iface in ifaces) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val host = addr.hostAddress ?: continue
                    if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                        return host
                    }
                }
            }
        }
        return null
    }

    companion object {
        private val UPLOAD_HTML = """
            <!doctype html>
            <html lang="bg">
            <head>
              <meta charset="utf-8"/>
              <meta name="viewport" content="width=device-width,initial-scale=1"/>
              <title>Рисувай с мен — Качи нови рисунки</title>
              <style>
                body{font-family:system-ui,sans-serif;max-width:720px;margin:24px auto;padding:0 16px;background:#faf7ff;color:#222}
                .card{background:#fff;border-radius:16px;padding:18px;margin:16px 0;box-shadow:0 2px 10px rgba(0,0,0,.06)}
                h1{color:#6a1b9a} textarea{width:100%;height:140px;font-family:monospace}
                button{background:#6a1b9a;color:#fff;border:0;border-radius:10px;padding:10px 16px;font-size:15px;cursor:pointer}
                .item{display:flex;justify-content:space-between;align-items:center;padding:8px 0;border-bottom:1px solid #eee}
              </style>
            </head>
            <body>
              <h1>🎨 Рисувай с мен — Качване на рисунки</h1>
              <div class="card">
                <h3>Качи JSON рисунка (или SVG файл)</h3>
                <input id="title" placeholder="Заглавие на български (за SVG)" style="width:100%;padding:8px;margin-bottom:8px"/>
                <input id="file" type="file" accept=".json,.svg"/><br/><br/>
                <button onclick="uploadFile()">Качи файла на таблета</button>
                <p id="msg"></p>
              </div>
              <div class="card">
                <h3>Качени рисунки на таблета</h3>
                <div id="list">Зареждане...</div>
              </div>
              <script>
                async function refresh(){
                  const r=await fetch('/api/drawings'); const d=await r.json();
                  const el=document.getElementById('list');
                  if(!d.drawings.length){el.innerHTML='<i>Няма качени рисунки все още.</i>';return;}
                  el.innerHTML=d.drawings.map(x=>`<div class="item"><span><b>${'$'}{x.title}</b> (${'$'}{x.steps} стъпки)</span><button onclick="del('${'$'}{x.id}')">Изтрий</button></div>`).join('');
                }
                async function del(id){await fetch('/api/drawings/'+id,{method:'DELETE'});refresh();}
                async function uploadFile(){
                  const f=document.getElementById('file').files[0]; if(!f) return;
                  const txt=await f.text();
                  const isSvg=f.name.toLowerCase().endsWith('.svg');
                  const url=isSvg?'/api/drawings/svg':'/api/drawings/vector';
                  const body=isSvg?JSON.stringify({title:document.getElementById('title').value||f.name.replace('.svg',''),svg:txt}):txt;
                  const r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body});
                  const d=await r.json();
                  document.getElementById('msg').innerText=r.ok?('Добавено: '+d.title):('Грешка: '+(d.error||r.status));
                  refresh();
                }
                refresh();
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
