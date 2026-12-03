package xyz.sam1112220.silvra.tv.remote

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import org.json.JSONObject
import xyz.sam1112220.silvra.core.player.Track
import xyz.sam1112220.silvra.core.remote.RemoteSubtitle
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID

/** What the remote receiver needs from the player. Main thread only. */
interface RemotePlayer {
    val isPrepared: Boolean
    val isPlaying: Boolean
    val position: Long
    val duration: Long
    fun setPlaying(play: Boolean)
    fun seekTo(ms: Long)
    fun stopPlayback()
    val queuePosition: Int
    val queueLength: Int
    fun goTo(index: Int): Boolean
    val title: String
    val episodeLabel: String?
    val posterUrl: String?
    val isEpisode: Boolean
    fun audioTracks(): List<Track>
    fun currentAudio(): String?
    fun selectAudio(id: String): Boolean
    fun subtitleTracks(): List<Track>
    fun currentSubtitle(): String?
    fun selectSubtitle(id: String?): Boolean
    fun addSubtitle(sub: RemoteSubtitle, select: Boolean)
    var subtitleDelay: Long
}

/** Player events pushed to phones; a no-op while the remote toggle is off (no listener). */
object RemoteBridge {
    interface Listener {
        fun event(method: String, data: JSONObject)
    }

    @Volatile var player: RemotePlayer? = null
        private set
    @Volatile var listener: Listener? = null

    fun attach(p: RemotePlayer) { player = p }
    fun detach(p: RemotePlayer) { if (player === p) player = null }

    fun emit(method: String, data: JSONObject = JSONObject()) {
        try { listener?.event(method, data) } catch (t: Throwable) { }
    }
}

/** Which Silvra screen is on top, for the phone's arrow keys. Installed only while the remote toggle is on. */
object RemoteForeground {
    private var current = WeakReference<Activity>(null)
    private var callbacks: Application.ActivityLifecycleCallbacks? = null

    @Synchronized
    fun install(app: Application, onTop: Activity?) {
        if (onTop != null) current = WeakReference(onTop)
        if (callbacks != null) return
        callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) = set(a)
            override fun onActivityPaused(a: Activity) = clear(a)
            override fun onActivityDestroyed(a: Activity) = clear(a)
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
        }.also { app.registerActivityLifecycleCallbacks(it) }
    }

    @Synchronized
    fun uninstall(app: Application) {
        callbacks?.let { app.unregisterActivityLifecycleCallbacks(it) }
        callbacks = null
        current = WeakReference(null)
    }

    @Synchronized fun get(): Activity? = current.get()?.takeIf { !it.isFinishing }
    @Synchronized private fun set(a: Activity) { current = WeakReference(a) }
    @Synchronized private fun clear(a: Activity) { if (current.get() === a) current = WeakReference(null) }
}

/** One-time pairing with a 6-digit code (PROTOCOL.md §2.3). Only SHA-256 hashes of tokens are stored. */
class RemotePairing(c: Context) {
    class PairingException(val code: Int, message: String) : Exception(message)

    private val prefs = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val random = SecureRandom()
    private var pendingCode: String? = null
    private var pendingClient: String? = null
    private var expires = 0L
    private var failures = 0
    private var lockedUntil = 0L

    @Synchronized
    fun deviceId(): String = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_id", it).apply() }

    @Synchronized
    fun start(clientId: String): String {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) throw PairingException(-32009, "Too many wrong codes, try again in a minute")
        val pc = pendingCode
        if (pc != null && now <= expires) {
            if (clientId == pendingClient) return pc
            throw PairingException(-32008, "Another phone is pairing right now")
        }
        return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000)).also { pendingCode = it; pendingClient = clientId; expires = now + 120_000 }
    }

    @Synchronized
    fun finish(clientId: String, clientName: String, code: String): String {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) throw PairingException(-32009, "Too many wrong codes, try again in a minute")
        if (pendingCode == null || now > expires || pendingCode != code || clientId != pendingClient) {
            if (++failures >= 5) { lockedUntil = now + 60_000; failures = 0; pendingCode = null }
            throw PairingException(-32001, "Wrong or expired code")
        }
        failures = 0
        pendingCode = null
        val raw = ByteArray(32).also { random.nextBytes(it) }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val all = JSONObject(prefs.getString("tokens", "{}")!!)
        all.put(hash(token), JSONObject().put("clientId", clientId).put("name", clientName))
        prefs.edit().putString("tokens", all.toString()).apply()
        return token
    }

    fun isValid(token: String?): Boolean = !token.isNullOrEmpty() && try { JSONObject(prefs.getString("tokens", "{}")!!).has(hash(token)) } catch (t: Throwable) { false }

    companion object {
        private const val PREFS = "remote_pairing"
        fun forgetAll(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("tokens").apply()
        fun pairedCount(c: Context): Int = try { JSONObject(c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tokens", "{}")!!).length() } catch (t: Throwable) { 0 }
        private fun hash(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
