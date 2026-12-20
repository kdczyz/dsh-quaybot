package com.dsh.remote.net

import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater

/**
 * 局域网分片短连接 HTTP-Mux 桥接客户端（参考 ds-harness-remote 局域网直连思路）。
 *
 * 为什么不走单条长连接（SSH direct-tcpip 或单条 WebSocket）：
 * 部分局域网路由器/代理链路在单条 TCP 连接累计下行达 ~40KB 时会触发重置（EOFException/Connection reset）。
 * 本桥接通过宿主机本地环回连 `127.0.0.1:<dshPort>/api/remote.mux`（无丢包、无延迟），
 * 对手机侧则将所有帧压缩并切分为 <=18KB 的 `Connection: close` 短连接 HTTP `/send` 与 `/poll`，
 * 每次请求使用全新 TCP 连接，彻底避开单连接 40KB 断流限制，同时保持长轮询毫秒级实时收发。
 */
data class LanBridgeEndpoint(
    val baseUrl: String,
    val token: String,
    val targetPort: Int,
)

class LanMuxSocket(
    private val endpoint: LanBridgeEndpoint,
    private val cookieProvider: () -> String?,
) {
    private val _events = MutableSharedFlow<GatewayWebSocket.WsEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<GatewayWebSocket.WsEvent> = _events

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendExecutor = Executors.newSingleThreadExecutor()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile private var closed = false
    @Volatile var isOpen: Boolean = false
        private set
    @Volatile private var activePollCall: okhttp3.Call? = null
    private var pollJob: Job? = null

    private val client = sharedBridgeClient

    /** 事件缓冲满时挂起发射：LAN 链路下的快照/中断事件不能静默丢弃。 */
    private suspend fun emitEvent(ev: GatewayWebSocket.WsEvent) {
        _events.emit(ev)
    }

    fun connect() {
        if (closed) return
        pollJob = scope.launch {
            try {
                val cookie = cookieProvider().orEmpty()
                val bodyJson = buildString {
                    append("{\"targetPort\":")
                    append(endpoint.targetPort)
                    append(",\"cookie\":")
                    append(org.json.JSONObject.quote(cookie))
                    append('}')
                }
                val connectReq = Request.Builder()
                    .url("${endpoint.baseUrl}/connect")
                    .header("Authorization", "Bearer ${endpoint.token}")
                    .header("Connection", "close")
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                val ok = client.newCall(connectReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        android.util.Log.w("DshLan", "bridge /connect HTTP ${resp.code}: $raw")
                        null
                    } else {
                        resp
                    }
                }
                if (ok == null || closed) {
                    emitEvent(GatewayWebSocket.WsEvent.Failed(IllegalStateException("lan bridge connect failed")))
                    return@launch
                }

                android.util.Log.i("DshLan", "bridge connected -> ${endpoint.baseUrl} target=${endpoint.targetPort}")
                isOpen = true
                val syntheticResp = okhttp3.Response.Builder()
                    .request(connectReq)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(101)
                    .message("Switching Protocols")
                    .build()
                emitEvent(GatewayWebSocket.WsEvent.Opened(syntheticResp))

                var seq = 0L
                val chunkBuf = HashMap<Long, Array<String?>>()
                var consecutiveErrors = 0
                while (isActive && !closed) {
                    val pollReq = Request.Builder()
                        .url("${endpoint.baseUrl}/poll?after=$seq&waitMs=8000&maxBytes=18432")
                        .header("Authorization", "Bearer ${endpoint.token}")
                        .header("Connection", "close")
                        .get()
                        .build()
                    val pollText = try {
                        val call = client.newCall(pollReq)
                        activePollCall = call
                        call.execute().use { resp ->
                            if (!resp.isSuccessful) {
                                throw IllegalStateException("poll HTTP ${resp.code}")
                            }
                            resp.body?.string().orEmpty()
                        }
                    } catch (e: Exception) {
                        if (closed) break
                        consecutiveErrors++
                        android.util.Log.w("DshLan", "poll error #$consecutiveErrors: ${e.message}")
                        if (consecutiveErrors >= 3) {
                            emitEvent(GatewayWebSocket.WsEvent.Failed(e))
                            break
                        }
                        kotlinx.coroutines.delay(150)
                        continue
                    }
                    consecutiveErrors = 0
                    if (pollText.isBlank()) continue

                    val obj = json.parseToJsonElement(pollText).jsonObject
                    val nextSeq = obj["nextSeq"]?.jsonPrimitive?.content?.toLongOrNull() ?: seq
                    seq = nextSeq
                    val items: JsonArray = obj["items"]?.jsonArray ?: JsonArray(emptyList())
                    for (elem in items) {
                        val item = elem.jsonObject
                        when (item["t"]?.jsonPrimitive?.content) {
                            "m" -> {
                                val d = item["d"]?.jsonPrimitive?.content ?: continue
                                emitEvent(GatewayWebSocket.WsEvent.Text(d))
                            }
                            "z" -> {
                                val id = item["id"]?.jsonPrimitive?.content?.toLongOrNull() ?: continue
                                val idx = item["i"]?.jsonPrimitive?.intOrNull ?: continue
                                val total = item["n"]?.jsonPrimitive?.intOrNull ?: continue
                                val d = item["d"]?.jsonPrimitive?.content ?: continue
                                val arr = chunkBuf.getOrPut(id) { arrayOfNulls(total) }
                                if (idx in 0 until arr.size) {
                                    arr[idx] = d
                                }
                                if (arr.all { it != null }) {
                                    chunkBuf.remove(id)
                                    val joined = arr.joinToString("")
                                    val full = decompressZlibBase64(joined)
                                    emitEvent(GatewayWebSocket.WsEvent.Text(full))
                                }
                            }
                        }
                    }
                    if (obj["closed"]?.jsonPrimitive?.booleanOrNull == true) {
                        emitEvent(GatewayWebSocket.WsEvent.Closed(1000, "lan bridge ws closed"))
                        break
                    }
                }
            } catch (e: Exception) {
                if (!closed) {
                    isOpen = false
                    android.util.Log.w("DshLan", "bridge loop failed: ${e.message}")
                    emitEvent(GatewayWebSocket.WsEvent.Failed(e))
                }
            } finally {
                isOpen = false
            }
        }
    }

    fun send(text: String): Boolean {
        if (closed) return false
        return try {
            sendExecutor.execute {
                if (closed) return@execute
                runCatching {
                    val req = Request.Builder()
                        .url("${endpoint.baseUrl}/send")
                        .header("Authorization", "Bearer ${endpoint.token}")
                        .header("Connection", "close")
                        .post(text.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            android.util.Log.w("DshLan", "bridge /send HTTP ${resp.code}")
                        }
                    }
                }.onFailure {
                    android.util.Log.w("DshLan", "bridge /send error: ${it.message}")
                }
            }
            true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            false
        }
    }

    fun close() {
        closed = true
        isOpen = false
        runCatching { activePollCall?.cancel() }
        activePollCall = null
        pollJob?.cancel()
        runCatching { sendExecutor.shutdownNow() }
        scope.cancel()
    }

    private fun decompressZlibBase64(b64: String): String {
        val compressed = Base64.decode(b64, Base64.DEFAULT)
        val inflater = Inflater()
        inflater.setInput(compressed)
        val out = ByteArrayOutputStream(compressed.size * 4)
        val buf = ByteArray(8192)
        try {
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && inflater.needsInput()) break
                if (n > 0) out.write(buf, 0, n)
            }
        } finally {
            inflater.end()
        }
        return out.toString("UTF-8")
    }

    companion object {
        private val sharedBridgeClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }

        private val probeClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                .connectTimeout(1200, TimeUnit.MILLISECONDS)
                .readTimeout(1200, TimeUnit.MILLISECONDS)
                .build()
        }

        /** 快速探测直连局域网桥接端口是否可达（NAT/外网环境会快速超时返回 false）。 */
        fun isReachable(baseUrl: String): Boolean = runCatching {
            val req = Request.Builder()
                .url("$baseUrl/health")
                .header("Connection", "close")
                .get()
                .build()
            probeClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)

        /**
         * 通过已认证的 SSH 会话在远端宿主机部署并启动零依赖 Python3 局域网分片桥接服务。
         * 输出格式：`LAN_BRIDGE=<port>:<token>`。
         */
        fun ensureServerScript(): String = """
            PY=""
            for c in /usr/bin/python3 python3; do
              if command -v "${'$'}c" >/dev/null 2>&1; then PY="$(command -v "${'$'}c")"; break; fi
            done
            if [ -z "${'$'}PY" ]; then echo "LAN_BRIDGE=none"; exit 0; fi
            mkdir -p "${'$'}HOME/.dsh"
            INFO="${'$'}HOME/.dsh/.lan-bridge.json"
            if [ -f "${'$'}INFO" ]; then
              OLD_PID=$(sed -n 's/.*"pid": *\([0-9]*\).*/\1/p' "${'$'}INFO" 2>/dev/null)
              OLD_PORT=$(sed -n 's/.*"port": *\([0-9]*\).*/\1/p' "${'$'}INFO" 2>/dev/null)
              OLD_TOK=$(sed -n 's/.*"token": *"\([^"]*\)".*/\1/p' "${'$'}INFO" 2>/dev/null)
              OLD_VER=$(sed -n 's/.*"ver": *\([0-9]*\).*/\1/p' "${'$'}INFO" 2>/dev/null)
              if [ "${'$'}OLD_VER" = "3" ] && [ -n "${'$'}OLD_PID" ] && kill -0 "${'$'}OLD_PID" 2>/dev/null && [ -n "${'$'}OLD_PORT" ] && [ -n "${'$'}OLD_TOK" ]; then
                echo "LAN_BRIDGE=${'$'}OLD_PORT:${'$'}OLD_TOK"
                exit 0
              fi
              if [ -n "${'$'}OLD_PID" ]; then kill "${'$'}OLD_PID" 2>/dev/null || true; fi
            fi
            cat <<'PYEOF' > "${'$'}HOME/.dsh/.dsh-lan-bridge.py"
            import base64, hashlib, http.client, http.server, json, os, secrets, socket, socketserver, struct, threading, time, urllib.parse, zlib

            INFO_PATH = os.path.expanduser("~/.dsh/.lan-bridge.json")
            TOKEN = secrets.token_hex(24)

            class WsBridge:
                def __init__(self):
                    self.lock = threading.Lock()
                    self.cond = threading.Condition(self.lock)
                    self.ws = None
                    self.buf = []
                    self.seq = 0
                    self.frame_id = 0
                    self.gen = 0
                    self.closed = False

                def connect(self, target_port, cookie):
                    with self.lock:
                        old = self.ws
                        self.ws = None
                        self.buf = []
                        self.seq = 0
                        self.gen += 1
                        my_gen = self.gen
                        self.closed = False
                    if old:
                        try: old.close()
                        except Exception: pass
                    s = socket.create_connection(("127.0.0.1", int(target_port)), timeout=5)
                    s.settimeout(None)
                    key = base64.b64encode(os.urandom(16)).decode("ascii")
                    hdrs = (
                        f"GET /api/remote.mux HTTP/1.1\r\n"
                        f"Host: 127.0.0.1:{target_port}\r\n"
                        f"Upgrade: websocket\r\n"
                        f"Connection: Upgrade\r\n"
                        f"Sec-WebSocket-Key: {key}\r\n"
                        f"Sec-WebSocket-Version: 13\r\n"
                    )
                    if cookie:
                        hdrs += f"Cookie: {cookie}\r\n"
                    hdrs += "\r\n"
                    s.sendall(hdrs.encode("utf-8"))
                    resp = b""
                    while b"\r\n\r\n" not in resp:
                        chunk = s.recv(4096)
                        if not chunk:
                            raise RuntimeError("ws handshake EOF")
                        resp += chunk
                    status_line = resp.split(b"\r\n", 1)[0].decode("latin1")
                    if " 101 " not in status_line:
                        s.close()
                        raise RuntimeError(f"ws handshake rejected: {status_line}")
                    extra = resp.split(b"\r\n\r\n", 1)[1]
                    with self.lock:
                        self.ws = s
                    t = threading.Thread(target=self._read_loop, args=(s, my_gen, extra), daemon=True)
                    t.start()
                    return my_gen

                def _recv_exact(self, s, buf, n):
                    while len(buf) < n:
                        c = s.recv(max(4096, n - len(buf)))
                        if not c:
                            return None
                        buf.extend(c)
                    out = bytes(buf[:n])
                    del buf[:n]
                    return out

                def _send_frame(self, opcode, payload):
                    with self.lock:
                        s = self.ws
                        if not s:
                            return False
                        mask = os.urandom(4)
                        ln = len(payload)
                        hdr = bytearray([0x80 | opcode])
                        if ln < 126:
                            hdr.append(0x80 | ln)
                        elif ln < 65536:
                            hdr.append(0x80 | 126)
                            hdr.extend(struct.pack("!H", ln))
                        else:
                            hdr.append(0x80 | 127)
                            hdr.extend(struct.pack("!Q", ln))
                        hdr.extend(mask)
                        masked = bytes(payload[i] ^ mask[i & 3] for i in range(ln))
                        s.sendall(bytes(hdr) + masked)
                        return True

                def send_text(self, data_bytes):
                    return self._send_frame(0x1, data_bytes)

                def _push_text(self, text, my_gen):
                    raw = text.encode("utf-8")
                    with self.lock:
                        if my_gen != self.gen:
                            return
                        if len(raw) <= 14000:
                            self.seq += 1
                            self.buf.append((self.seq, {"t": "m", "d": text}))
                        else:
                            self.frame_id += 1
                            fid = self.frame_id
                            comp = base64.b64encode(zlib.compress(raw, 6)).decode("ascii")
                            slices = [comp[i:i+12000] for i in range(0, len(comp), 12000)] or [""]
                            total = len(slices)
                            for idx, sl in enumerate(slices):
                                self.seq += 1
                                self.buf.append((self.seq, {"t": "z", "id": fid, "i": idx, "n": total, "d": sl}))
                        if len(self.buf) > 4000:
                            self.buf = self.buf[-2000:]
                        self.cond.notify_all()

                def _read_loop(self, s, my_gen, extra):
                    rbuf = bytearray(extra)
                    frag = bytearray()
                    frag_op = None
                    try:
                        while True:
                            h = self._recv_exact(s, rbuf, 2)
                            if not h:
                                break
                            fin = (h[0] & 0x80) != 0
                            op = h[0] & 0x0F
                            masked = (h[1] & 0x80) != 0
                            ln = h[1] & 0x7F
                            if ln == 126:
                                ext = self._recv_exact(s, rbuf, 2)
                                if not ext: break
                                ln = struct.unpack("!H", ext)[0]
                            elif ln == 127:
                                ext = self._recv_exact(s, rbuf, 8)
                                if not ext: break
                                ln = struct.unpack("!Q", ext)[0]
                            mask = self._recv_exact(s, rbuf, 4) if masked else None
                            payload = self._recv_exact(s, rbuf, ln) if ln > 0 else b""
                            if payload is None:
                                break
                            if mask:
                                payload = bytes(payload[i] ^ mask[i & 3] for i in range(ln))
                            if op == 0x8:
                                break
                            elif op == 0x9:
                                try: self._send_frame(0xA, payload)
                                except Exception: pass
                                continue
                            elif op == 0xA:
                                continue
                            if op != 0x0:
                                frag_op = op
                                frag = bytearray(payload)
                            else:
                                frag.extend(payload)
                            if fin and frag_op in (0x1, 0x2):
                                self._push_text(bytes(frag).decode("utf-8", errors="replace"), my_gen)
                                frag.clear()
                                frag_op = None
                    except Exception:
                        pass
                    finally:
                        try: s.close()
                        except Exception: pass
                        with self.lock:
                            if my_gen == self.gen:
                                self.closed = True
                                self.cond.notify_all()

                def poll(self, after_seq, wait_ms, max_bytes):
                    deadline = time.monotonic() + (wait_ms / 1000.0)
                    with self.lock:
                        while True:
                            items = []
                            total_bytes = 0
                            last_seq = after_seq
                            for sq, obj in self.buf:
                                if sq > after_seq:
                                    est = len(json.dumps(obj, ensure_ascii=False).encode("utf-8"))
                                    if items and total_bytes + est > max_bytes:
                                        break
                                    items.append(obj)
                                    total_bytes += est
                                    last_seq = sq
                            if items or self.closed:
                                return {"nextSeq": last_seq, "closed": self.closed, "items": items}
                            rem = deadline - time.monotonic()
                            if rem <= 0:
                                return {"nextSeq": after_seq, "closed": False, "items": []}
                            self.cond.wait(timeout=rem)

            BRIDGE = WsBridge()

            class Handler(http.server.BaseHTTPRequestHandler):
                protocol_version = "HTTP/1.1"
                def log_message(self, *a): pass
                def _reply(self, code, obj):
                    body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
                    self.send_response(code)
                    self.send_header("Content-Type", "application/json; charset=utf-8")
                    self.send_header("Content-Length", str(len(body)))
                    self.send_header("Connection", "close")
                    self.end_headers()
                    self.wfile.write(body)
                def _auth(self):
                    return self.headers.get("Authorization") == f"Bearer {TOKEN}"
                def do_GET(self):
                    u = urllib.parse.urlparse(self.path)
                    if u.path == "/health":
                        self._reply(200, {"ok": True})
                        return
                    if not self._auth():
                        self._reply(401, {"error": "unauthorized"})
                        return
                    if u.path == "/poll":
                        qs = urllib.parse.parse_qs(u.query)
                        after = int(qs.get("after", ["0"])[0])
                        wait_ms = min(10000, max(0, int(qs.get("waitMs", ["8000"])[0])))
                        max_bytes = min(24576, max(4096, int(qs.get("maxBytes", ["18432"])[0])))
                        self._reply(200, BRIDGE.poll(after, wait_ms, max_bytes))
                        return
                    self._reply(404, {"error": "not found"})
                def do_POST(self):
                    if not self._auth():
                        self._reply(401, {"error": "unauthorized"})
                        return
                    ln = int(self.headers.get("Content-Length", "0"))
                    body = self.rfile.read(ln) if ln > 0 else b""
                    if self.path == "/connect":
                        try:
                            req = json.loads(body.decode("utf-8"))
                            gen = BRIDGE.connect(req["targetPort"], req.get("cookie", ""))
                            self._reply(200, {"ok": True, "gen": gen})
                        except Exception as e:
                            self._reply(502, {"ok": False, "error": str(e)})
                        return
                    if self.path == "/send":
                        if BRIDGE.send_text(body):
                            self._reply(200, {"ok": True})
                        else:
                            self._reply(410, {"ok": False})
                        return
                    if self.path == "/rpc":
                        try:
                            req = json.loads(body.decode("utf-8"))
                            tp = int(req["targetPort"])
                            path = req["path"]
                            method = str(req.get("method", "POST")).upper()
                            cookie = req.get("cookie", "")
                            extra_hdrs = req.get("headers") or {}
                            body_b64 = req.get("bodyB64")
                            if body_b64 is not None:
                                payload = base64.b64decode(body_b64)
                            else:
                                raw_body = req.get("body")
                                payload = raw_body.encode("utf-8") if isinstance(raw_body, str) and raw_body != "" else (b"" if method == "POST" else None)
                            binary_mode = bool(req.get("binary", False))
                            conn = http.client.HTTPConnection("127.0.0.1", tp, timeout=30)
                            hdrs = {"Host": f"127.0.0.1:{tp}"}
                            if isinstance(extra_hdrs, dict):
                                for hk, hv in extra_hdrs.items():
                                    if hk and hv is not None and str(hk).lower() not in ("host", "cookie"):
                                        hdrs[str(hk)] = str(hv)
                            if payload is not None and "content-type" not in {k.lower() for k in hdrs}:
                                hdrs["Content-Type"] = "application/json"
                            if cookie:
                                hdrs["Cookie"] = cookie
                            conn.request(method, path, body=payload, headers=hdrs)
                            r = conn.getresponse()
                            raw = r.read()
                            resp_hdrs = {str(k).lower(): str(v) for k, v in r.getheaders()}
                            conn.close()
                            if binary_mode:
                                out_obj = {"status": r.status, "headers": resp_hdrs}
                                if len(raw) > 12000:
                                    out_obj["zb64"] = base64.b64encode(zlib.compress(raw, 6)).decode("ascii")
                                else:
                                    out_obj["b64"] = base64.b64encode(raw).decode("ascii")
                                self._reply(200, out_obj)
                            elif len(raw) > 12000:
                                z = base64.b64encode(zlib.compress(raw, 6)).decode("ascii")
                                self._reply(200, {"status": r.status, "z": z})
                            else:
                                self._reply(200, {"status": r.status, "body": raw.decode("utf-8", errors="replace")})
                        except Exception as e:
                            self._reply(502, {"status": 502, "body": str(e)})
                        return
                    self._reply(404, {"error": "not found"})

            class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
                allow_reuse_address = True
                daemon_threads = True

            srv = Server(("0.0.0.0", 0), Handler)
            port = srv.server_address[1]
            tmp = INFO_PATH + ".tmp"
            with open(tmp, "w") as f:
                json.dump({"ver": 3, "pid": os.getpid(), "port": port, "token": TOKEN}, f)
            os.chmod(tmp, 0o600)
            os.replace(tmp, INFO_PATH)
            srv.serve_forever()
            PYEOF
            rm -f "${'$'}INFO"
            nohup "${'$'}PY" "${'$'}HOME/.dsh/.dsh-lan-bridge.py" >/tmp/dsh-lan-bridge.log 2>&1 </dev/null &
            i=0
            while [ "${'$'}i" -lt 30 ]; do
              if [ -f "${'$'}INFO" ]; then
                PORT=$(sed -n 's/.*"port": *\([0-9]*\).*/\1/p' "${'$'}INFO" 2>/dev/null)
                TOK=$(sed -n 's/.*"token": *"\([^"]*\)".*/\1/p' "${'$'}INFO" 2>/dev/null)
                if [ -n "${'$'}PORT" ] && [ -n "${'$'}TOK" ]; then
                  echo "LAN_BRIDGE=${'$'}PORT:${'$'}TOK"
                  exit 0
                fi
              fi
              i=$((i + 1))
              sleep 0.1
            done
            echo "LAN_BRIDGE=none"
        """.trimIndent()
    }
}
