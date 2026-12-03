package xyz.sam1112220.silvra.core

import android.content.Context
import android.os.Build
import okhttp3.OkHttpClient
import xyz.sam1112220.silvra.core.net.CloudflareIp
import java.util.Locale
import java.util.concurrent.TimeUnit

/** One OkHttp client per app (TLS 1.2+/1.3, connection pool shared by AList, TMDB, subtitles and streaming). */
object Http {
    @Volatile private var client: OkHttpClient? = null

    fun client(): OkHttpClient = client ?: synchronized(this) {
        client ?: OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            // Cloudflare Preferred IP for AList / OpenList servers marked as proxied; system DNS for everything else.
            .dns(CloudflareIp.dns)
            .build().also { client = it }
    }

    fun userAgent(app: String, version: String) = "$app/$version (Android ${Build.VERSION.RELEASE})"
}

/** Saved resume positions (app-private preferences). */
object Positions {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("positions", Context.MODE_PRIVATE)

    fun get(c: Context, key: String): Long = prefs(c).getLong(key, 0)

    /** Keeps positions between 30 s and 95 % of the duration; anything else counts as unwatched or finished. */
    fun save(c: Context, key: String, position: Long, duration: Long) {
        val e = prefs(c).edit()
        if (position < 30_000 || (duration > 0 && position > duration * 0.95)) e.remove(key) else e.putLong(key, position)
        if (duration > 0) e.putLong("d:$key", duration)
        e.putLong("t:$key", System.currentTimeMillis()).apply()
    }

    /** Watched fraction 0..1 of a file with a saved position (0 when unknown). */
    fun progress(c: Context, key: String): Float {
        val p = get(c, key)
        val d = prefs(c).getLong("d:$key", 0)
        return if (p > 0 && d > 0) (p.toFloat() / d).coerceIn(0f, 1f) else 0f
    }

    fun clear(c: Context, key: String) = prefs(c).edit().remove(key).putLong("t:$key", System.currentTimeMillis()).apply()

    fun lastPlayed(c: Context, key: String): Long = prefs(c).getLong("t:$key", 0)

    fun format(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }
}
