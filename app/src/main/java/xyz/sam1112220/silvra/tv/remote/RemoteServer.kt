package xyz.sam1112220.silvra.tv.remote

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import xyz.sam1112220.silvra.core.Silvra
import xyz.sam1112220.silvra.core.player.Track
import xyz.sam1112220.silvra.core.remote.RemoteSession
import xyz.sam1112220.silvra.core.remote.RemoteSubtitle
import xyz.sam1112220.silvra.core.remote.Rpc
import xyz.sam1112220.silvra.core.remote.RpcException
import xyz.sam1112220.silvra.core.vfs.Sources
import xyz.sam1112220.silvra.tv.BuildConfig
import xyz.sam1112220.silvra.tv.Features
import xyz.sam1112220.silvra.tv.MainActivity
import xyz.sam1112220.silvra.tv.PlayerActivity
import xyz.sam1112220.silvra.tv.R
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * HTTP JSON-RPC ({@code POST /jsonrpc}) and WebSocket ({@code /jsonrpc/ws}) server of the remote receiver
 * (PROTOCOL.md §2). Answers only devices on the local network; player work runs on the main thread.
 */
class RemoteServer(private val app: Context, private val pairing: RemotePairing, port: Int) : NanoWSD(port), RemoteBridge.Listener {

    private class Client { @Volatile var authed = false }

    private val sockets = CopyOnWriteArraySet<Socket>()
    private val sender = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var lastOpen = 0L
    private var muted = false

    private val progress = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                val p = RemoteBridge.player
                if (p != null && p.isPlaying && sockets.isNotEmpty()) {
                    val pos = p.position; val dur = p.duration
                    broadcast("Silvra.OnProgress", JSONObject().put("time", Rpc.time(pos)).put("totaltime", Rpc.time(dur))
                        .put("percentage", if (dur > 0) pos * 100.0 / dur else 0.0).put("speed", 1).put("position", p.queuePosition))
                }
            } catch (t: Throwable) { }
            main.postDelayed(this, 1000)
        }
    }

    fun startServer() {
        start(60_000, true)
        running = true
        main.post(progress)
    }

    fun stopServer() {
        running = false
        main.removeCallbacks(progress)
        val open = sockets.toList()
        sockets.clear()
        sender.execute { open.forEach { try { it.close(WebSocketFrame.CloseCode.GoingAway, "service stopped", false) } catch (t: Throwable) { } } }
        sender.shutdown()
        stop()
    }

    // ------------------------------------------------------------------ HTTP / WebSocket

    override fun serve(session: IHTTPSession): Response = try {
        when {
            !isLocal(session.remoteIpAddress) -> newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Local network only")
            isWebsocketRequested(session) && session.uri != Silvra.REMOTE_WS_PATH -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
            else -> super.serve(session)
        }
    } catch (t: Throwable) {
        newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Error")
    }

    override fun serveHttp(session: IHTTPSession): Response = try {
        if (session.uri != Silvra.REMOTE_HTTP_PATH) newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        else if (session.method != NanoHTTPD.Method.POST) newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, "text/plain", "Use POST").apply { addHeader("Allow", "POST") }
        else {
            val n = session.headers["content-length"]?.trim()?.toLongOrNull() ?: -1
            when {
                n < 0 -> newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "Content-Length required")
                n > MAX_BODY -> newFixedLengthResponse(Response.Status.PAYLOAD_TOO_LARGE, "text/plain", "Too large")
                else -> {
                    val body = String(readExactly(session.inputStream, n.toInt()), Charsets.UTF_8)
                    val auth = session.headers["authorization"]
                    val bearer = if (auth != null && auth.startsWith("Bearer ", true)) auth.substring(7).trim() else null
                    val out = handle(body, Client(), bearer)
                    if (out == null) newFixedLengthResponse(Response.Status.NO_CONTENT, JSON, "")
                    else newFixedLengthResponse(Response.Status.OK, JSON, out)
                }
            }
        }
    } catch (t: Throwable) {
        newFixedLengthResponse(Response.Status.OK, JSON, error(null, Rpc.INTERNAL_ERROR, "Internal error"))
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket = Socket(handshake)

    private inner class Socket(h: IHTTPSession) : WebSocket(h) {
        val client = Client()
        override fun onOpen() { sockets += this }
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, byRemote: Boolean) { sockets -= this }
        override fun onMessage(frame: WebSocketFrame) {
            try {
                val text = frame.textPayload ?: return
                if (text.length > MAX_BODY) return
                handle(text, client, null)?.let { send(it) }
            } catch (t: Throwable) { }
        }
        override fun onPong(pong: WebSocketFrame?) = Unit
        override fun onException(e: IOException?) { sockets -= this }
    }

    // ------------------------------------------------------------------ notifications (PROTOCOL.md §2.7)

    fun broadcast(method: String, data: JSONObject) {
        if (sockets.isEmpty()) return
        val msg = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", JSONObject().put("data", data).put("sender", "silvra")).toString()
        try {
            sender.execute { sockets.filter { it.client.authed }.forEach { s -> try { s.send(msg) } catch (t: Throwable) { sockets -= s } } }
        } catch (t: Throwable) { }
    }

    override fun event(method: String, data: JSONObject) {
        val withItem = method in setOf("Player.OnPlay", "Player.OnPause", "Player.OnResume", "Player.OnStop")
        broadcast(method, if (withItem) itemData(data) else data)
    }

    private fun itemData(extra: JSONObject): JSONObject {
        val p = RemoteBridge.player ?: return extra
        return try {
            extra.put("item", itemJson(p).getJSONObject("item")).put("player", JSONObject().put("playerid", 1).put("speed", if (p.isPlaying) 1 else 0))
        } catch (t: Throwable) { extra }
    }

    // ------------------------------------------------------------------ JSON-RPC

    private fun handle(text: String, client: Client, bearer: String?): String? {
        var id: Any? = null
        return try {
            val req = try { JSONTokener(text).nextValue() } catch (t: Throwable) { return error(null, Rpc.PARSE_ERROR, "Parse error") }
            if (req !is JSONObject) return error(null, Rpc.INVALID_REQUEST, "Batches are not supported")
            id = req.opt("id")
            val method = req.opt("method") as? String
            if (req.opt("jsonrpc") != "2.0" || method == null) return error(id, Rpc.INVALID_REQUEST, "Invalid request")
            val params = req.optJSONObject("params") ?: JSONObject()
            val result = dispatch(method, params, client, bearer)
            if (id == null) null else JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()
        } catch (e: RpcException) {
            error(id, e.code, e.message)
        } catch (t: Throwable) {
            error(id, Rpc.INTERNAL_ERROR, t.message)
        }
    }

    private fun dispatch(method: String, p: JSONObject, client: Client, bearer: String?): Any {
        when (method) {
            "JSONRPC.Ping" -> return "pong"
            "JSONRPC.Version" -> return JSONObject().put("version", JSONObject().put("major", 1).put("minor", 0).put("patch", 0))
            "Silvra.GetInfo" -> return info(client.authed || pairing.isValid(bearer))
            "Silvra.Pair" -> return pair(p)
            "Silvra.Auth" -> {
                if (!pairing.isValid(p.optString("token"))) throw RpcException(Rpc.NOT_PAIRED, "Invalid token")
                client.authed = true
                return "OK"
            }
        }
        if (!client.authed && !pairing.isValid(bearer)) throw RpcException(Rpc.NOT_PAIRED, "Not paired")
        return when {
            method == "Player.Open" -> open(p)
            method == "Player.GetActivePlayers" -> onMain { JSONArray().apply { if (RemoteBridge.player != null) put(JSONObject().put("playerid", 1).put("type", "video")) } }
            method == "Application.GetProperties" -> appProperties(p)
            method == "Application.SetVolume" -> setVolume(p)
            method == "Application.SetMute" -> setMute(p)
            method == "Input.SendText" -> sendText(p)
            method.startsWith("Input.") -> input(method)
            method.startsWith("Player.") -> player(method, p)
            else -> throw RpcException(Rpc.METHOD_NOT_FOUND, "Method not found: $method")
        }
    }

    private fun info(paired: Boolean): JSONObject {
        val f = JSONObject().put("alist", Features.isOn(app, Features.ALIST)).put("ffmpegAudio", Features.isOn(app, Features.FFMPEG_AUDIO))
            .put("softwareVideo", Features.isOn(app, Features.SOFTWARE_VIDEO)).put("passthrough", Features.isOn(app, Features.PASSTHROUGH))
            .put("readDirectoryConfig", Features.isOn(app, Features.READ_DIR_CONFIG))
        val o = JSONObject().put("app", "tv").put("appName", app.getString(R.string.app_name)).put("version", BuildConfig.VERSION_NAME)
            .put("deviceId", pairing.deviceId()).put("deviceName", RemoteService.deviceName(app)).put("proto", Silvra.PROTOCOL_VERSION)
            .put("paired", paired).put("features", f)
        if (audio().isVolumeFixed) o.put("fixedVolume", true)
        return o
    }

    private fun pair(p: JSONObject): JSONObject {
        val clientId = p.optString("clientId")
        val clientName = p.optString("clientName").take(64)
        if (clientId.isEmpty() || clientId.length > 128) throw RpcException(Rpc.INVALID_PARAMS, "clientId is required")
        val code = p.optString("code")
        try {
            if (code.isEmpty()) {
                val shown = pairing.start(clientId)
                main.post { PairCodeActivity.show(app, shown, clientName) }
                broadcast("Silvra.OnPairingRequest", JSONObject().put("clientName", clientName))
                return JSONObject().put("status", "code_required")
            }
            val token = pairing.finish(clientId, clientName, code)
            main.post { PairCodeActivity.dismiss() }
            return JSONObject().put("status", "paired").put("token", token)
        } catch (e: RemotePairing.PairingException) {
            throw RpcException(e.code, e.message ?: "Pairing failed")
        }
    }

    private fun open(p: JSONObject): Any {
        val s = RemoteSession.parse(p)
        for (it in s.queue) validate(it.url, it.smbUser)
        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastOpen < 1200) throw RpcException(Rpc.BUSY, "Still opening the previous video")
            lastOpen = now
        }
        return onMain {
            if (RemoteForeground.get() == null && !Settings.canDrawOverlays(app)) {
                throw RpcException(Rpc.APP_NOT_FOREGROUND, "Open Silvra TV on the television first")
            }
            PlayerActivity.remoteSession = s      // a running player receives it in onNewIntent (singleTask)
            app.startActivity(Intent(app, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REMOTE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            "OK"
        }
    }

    private fun validate(url: String, smbUser: String?) {
        val l = url.lowercase()
        when {
            l.startsWith("http://") || l.startsWith("https://") -> try { java.net.URI(url.replace(" ", "%20")) } catch (t: Throwable) { throw RpcException(Rpc.UNSUPPORTED_URL, "Malformed address") }
            l.startsWith("smb://") -> if (Sources.sourceIdOf(url) == null && smbUser.isNullOrEmpty()) throw RpcException(Rpc.SOURCE_NOT_CONFIGURED, "SMB share not configured on this TV")
            else -> throw RpcException(Rpc.UNSUPPORTED_URL, "Only http, https and smb addresses can be played")
        }
    }

    private fun player(method: String, p: JSONObject): Any = onMain {
        val pl = RemoteBridge.player ?: throw RpcException(Rpc.NO_ACTIVE_PLAYER, "Nothing is playing")
        when (method) {
            "Player.PlayPause" -> {
                val target = (p.opt("play") as? Boolean) ?: !pl.isPlaying
                pl.setPlaying(target)
                JSONObject().put("speed", if (target) 1 else 0)
            }
            "Player.Stop" -> { pl.stopPlayback(); "OK" }
            "Player.Seek" -> {
                if (!pl.isPrepared) throw RpcException(Rpc.BUSY, "Still loading")
                val t = Rpc.seekTarget(p.opt("value"), pl.position, pl.duration)
                pl.seekTo(t)
                val d = pl.duration
                JSONObject().put("time", Rpc.time(t)).put("totaltime", Rpc.time(d)).put("percentage", if (d > 0) t * 100.0 / d else 0.0)
            }
            "Player.GoTo" -> {
                val i = Rpc.resolveIndex(p.opt("to"), pl.queuePosition, pl.queueLength, "queue entry")
                if (!pl.goTo(i)) throw RpcException(Rpc.INVALID_PARAMS, "No such queue entry")
                "OK"
            }
            "Player.GetItem" -> itemJson(pl)
            "Player.GetProperties" -> properties(pl, p.optJSONArray("properties"))
            "Player.SetAudioStream" -> {
                val tracks = pl.audioTracks()
                val cur = tracks.indexOfFirst { it.id == pl.currentAudio() }.coerceAtLeast(0)
                val i = Rpc.resolveIndex(p.opt("stream"), cur, tracks.size, "audio stream")
                if (!pl.selectAudio(tracks[i].id)) throw RpcException(Rpc.INVALID_PARAMS, "No such audio stream")
                "OK"
            }
            "Player.SetSubtitle" -> {
                val s = p.opt("subtitle")
                val tracks = pl.subtitleTracks()
                when {
                    s == null && p.has("enable") -> if (p.optBoolean("enable")) tracks.firstOrNull()?.let { pl.selectSubtitle(it.id) } else pl.selectSubtitle(null)
                    s == "off" -> pl.selectSubtitle(null)
                    s == "on" -> if (pl.currentSubtitle() == null) tracks.firstOrNull()?.let { pl.selectSubtitle(it.id) }
                    else -> {
                        if (tracks.isEmpty()) throw RpcException(Rpc.INVALID_PARAMS, "No subtitles")
                        val cur = tracks.indexOfFirst { it.id == pl.currentSubtitle() }.coerceAtLeast(0)
                        val i = Rpc.resolveIndex(s, cur, tracks.size, "subtitle")
                        if (!pl.selectSubtitle(tracks[i].id)) throw RpcException(Rpc.INVALID_PARAMS, "No such subtitle")
                        if (p.has("enable") && !p.optBoolean("enable")) pl.selectSubtitle(null)
                    }
                }
                "OK"
            }
            "Player.AddSubtitle" -> {
                val sub = p.optJSONObject("subtitle")?.let(RemoteSubtitle::parse) ?: throw RpcException(Rpc.INVALID_PARAMS, "subtitle needs url or data")
                val before = pl.subtitleTracks().size
                pl.addSubtitle(sub, p.optBoolean("select", true))
                JSONObject().put("index", before)
            }
            "Player.SetSubtitleDelay" -> {
                pl.subtitleDelay = p.optLong("delay")
                broadcast("Player.OnPropertyChanged", JSONObject().put("property", JSONObject().put("subtitledelay", pl.subtitleDelay)))
                "OK"
            }
            else -> throw RpcException(Rpc.METHOD_NOT_FOUND, "Method not found: $method")
        }
    }

    private fun audio() = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private fun volumePercent(): Int {
        val am = audio()
        return Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / maxOf(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)))
    }

    private fun appProperties(p: JSONObject): JSONObject {
        val o = JSONObject()
        val w = p.optJSONArray("properties") ?: return o
        for (i in 0 until w.length()) when (val k = w.optString(i)) {
            "volume" -> o.put(k, volumePercent()); "muted" -> o.put(k, muted)
            "name" -> o.put(k, app.getString(R.string.app_name)); "version" -> o.put(k, BuildConfig.VERSION_NAME)
        }
        return o
    }

    private fun setVolume(p: JSONObject): Int {
        val am = audio()
        val max = maxOf(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val target = when (val v = p.opt("volume")) {
            "increment" -> minOf(max, cur + 1)
            "decrement" -> maxOf(0, cur - 1)
            is Number -> Math.round(v.toInt().coerceIn(0, 100) * max / 100f)
            else -> throw RpcException(Rpc.INVALID_PARAMS, "volume must be 0-100, increment or decrement")
        }
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        val now = volumePercent()
        broadcast("Application.OnVolumeChanged", JSONObject().put("volume", now).put("muted", muted))
        return now
    }

    private fun setMute(p: JSONObject): Boolean {
        val target = (p.opt("mute") as? Boolean) ?: !muted
        audio().adjustStreamVolume(AudioManager.STREAM_MUSIC, if (target) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
        muted = target
        broadcast("Application.OnVolumeChanged", JSONObject().put("volume", volumePercent()).put("muted", muted))
        return muted
    }

    /**
     * Input.SendText: writes the phone's text into the TV text field that has focus (browse or edit state, no OK
     * needed), commits it with the field's own save action and confirms on screen. Result:
     * `{ "filled": true, "saved": bool, "field": "<label>" }`; `-32010` when no text field has focus.
     */
    private fun sendText(p: JSONObject): Any {
        if (!p.has("text")) throw RpcException(Rpc.INVALID_PARAMS, "text is required")
        val text = p.optString("text").trimEnd('\r', '\n')
        if (text.length > Rpc.MAX_SEND_TEXT) throw RpcException(Rpc.INVALID_PARAMS, "text is too long")
        return onMain {
            if (RemoteForeground.get() == null) throw RpcException(Rpc.APP_NOT_FOREGROUND, "Silvra TV is not on screen")
            val field = xyz.sam1112220.silvra.tv.ui.TvInputFocus.current
            if (field == null) {
                android.widget.Toast.makeText(app, R.string.input_no_focus, android.widget.Toast.LENGTH_SHORT).show()
                throw RpcException(Rpc.NO_INPUT_FOCUSED, "No text field has focus")
            }
            val saved = field.fill(text)
            android.widget.Toast.makeText(app, if (saved) R.string.input_filled_saved else R.string.input_filled, android.widget.Toast.LENGTH_SHORT).show()
            JSONObject().put("filled", true).put("saved", saved).put("field", field.label)
        }
    }

    private fun input(method: String): Any {
        val key = when (method) {
            "Input.Up" -> KeyEvent.KEYCODE_DPAD_UP; "Input.Down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "Input.Left" -> KeyEvent.KEYCODE_DPAD_LEFT; "Input.Right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "Input.Select" -> KeyEvent.KEYCODE_DPAD_CENTER; "Input.Back" -> KeyEvent.KEYCODE_BACK
            "Input.ContextMenu" -> KeyEvent.KEYCODE_MENU; "Input.Info" -> KeyEvent.KEYCODE_INFO
            "Input.Home" -> -1
            else -> throw RpcException(Rpc.METHOD_NOT_FOUND, "Method not found: $method")
        }
        return onMain {
            if (key == -1) {
                if (RemoteForeground.get() == null && !Settings.canDrawOverlays(app)) throw RpcException(Rpc.APP_NOT_FOREGROUND, "Silvra TV is not on screen")
                app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            } else {
                val a = RemoteForeground.get() ?: throw RpcException(Rpc.APP_NOT_FOREGROUND, "Silvra TV is not on screen")
                val t = SystemClock.uptimeMillis()
                a.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, key, 0))
                a.dispatchKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, key, 0))
            }
            "OK"
        }
    }

    private fun <T> onMain(work: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return work()
        val task = FutureTask(work)
        main.post(task)
        return try {
            task.get(20, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            task.cancel(false)
            throw RpcException(Rpc.STREAM_FAILED, "The TV did not respond in time")
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
    }

    companion object {
        private const val MAX_BODY = 2 * 1024 * 1024
        private const val JSON = "application/json; charset=utf-8"

        fun error(id: Any?, code: Int, message: String?): String = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message ?: "").put("data", JSONObject().put("reason", message ?: ""))).toString()

        fun isLocal(ip: String?): Boolean = try {
            val a = InetAddress.getByName(ip ?: return false)
            a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || (a.address.size == 16 && (a.address[0].toInt() and 0xFE) == 0xFC)
        } catch (t: Throwable) { false }

        private fun readExactly(input: InputStream, n: Int): ByteArray {
            val out = ByteArrayOutputStream(minOf(n, 65536))
            val buf = ByteArray(8192)
            var left = n
            while (left > 0) {
                val r = input.read(buf, 0, minOf(buf.size, left))
                if (r < 0) throw IOException("body truncated")
                out.write(buf, 0, r); left -= r
            }
            return out.toByteArray()
        }

        fun itemJson(p: RemotePlayer): JSONObject {
            val art = JSONObject().apply { p.posterUrl?.let { put("poster", it) } }
            val label = p.episodeLabel
            return JSONObject().put("item", JSONObject().put("type", if (p.isEpisode) "episode" else "movie")
                .put("label", if (label == null) p.title else "${p.title} · $label").put("title", p.title).put("art", art)
                .put("silvra", JSONObject().put("episodeLabel", label ?: JSONObject.NULL).put("position", p.queuePosition).put("queueLength", p.queueLength)))
        }

        fun properties(p: RemotePlayer, wanted: JSONArray?): JSONObject {
            val o = JSONObject()
            if (wanted == null) return o
            val pos = p.position; val dur = p.duration
            fun tracks(list: List<Track>, sub: Boolean) = JSONArray().apply {
                list.forEachIndexed { i, t -> put(JSONObject().put("index", i).put("name", t.name).put("language", t.language ?: "").apply { if (sub) put("external", t.external) }) }
            }
            fun current(list: List<Track>, id: String?, sub: Boolean): Any {
                val i = list.indexOfFirst { it.id == id }
                return if (i < 0) JSONObject() else tracks(list, sub).getJSONObject(i)
            }
            for (i in 0 until wanted.length()) when (val k = wanted.optString(i)) {
                "time" -> o.put(k, Rpc.time(pos)); "totaltime" -> o.put(k, Rpc.time(dur))
                "percentage" -> o.put(k, if (dur > 0) pos * 100.0 / dur else 0.0)
                "speed" -> o.put(k, if (p.isPlaying) 1 else 0); "canseek" -> o.put(k, p.isPrepared && dur > 0)
                "position" -> o.put(k, p.queuePosition)
                "audiostreams" -> o.put(k, tracks(p.audioTracks(), false))
                "currentaudiostream" -> o.put(k, current(p.audioTracks(), p.currentAudio(), false))
                "subtitles" -> o.put(k, tracks(p.subtitleTracks(), true))
                "currentsubtitle" -> o.put(k, current(p.subtitleTracks(), p.currentSubtitle(), true))
                "subtitleenabled" -> o.put(k, p.currentSubtitle() != null)
                "subtitledelay" -> o.put(k, p.subtitleDelay)
            }
            return o
        }
    }
}
