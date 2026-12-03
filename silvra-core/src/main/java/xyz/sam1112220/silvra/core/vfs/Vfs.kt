package xyz.sam1112220.silvra.core.vfs

import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import xyz.sam1112220.silvra.core.model.SourceConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** One directory entry. Directory URLs end with '/'. */
data class Entry(val name: String, val url: String, val dir: Boolean, val size: Long, val modified: Long)

/** Read access to a library source. Writing lives only in the phone app (the TVs never write). */
interface Vfs {
    fun list(dirUrl: String): List<Entry>
    fun readAll(url: String, maxBytes: Int): ByteArray
    fun exists(url: String): Boolean
    /** Opens a file for reading from {@code offset}. The caller closes the stream. */
    fun open(url: String, offset: Long): InputStream
    fun length(url: String): Long
}

/** Registry of configured sources: picks the Vfs for a library URL. */
object Sources {
    private val vfs = ConcurrentHashMap<String, Vfs>()
    private val configs = ConcurrentHashMap<String, SourceConfig>()

    @Synchronized
    fun register(list: List<SourceConfig>, alistFactory: (SourceConfig) -> AListClient) {
        vfs.clear()
        configs.clear()
        xyz.sam1112220.silvra.core.net.CloudflareIp.setServers(list.filter { it.isComplete() })
        for (s in list) {
            if (!s.isComplete()) continue
            configs[s.id] = s
            vfs[s.id] = when (s.type) {
                SourceConfig.Type.SMB -> SmbVfs(s)
                SourceConfig.Type.ALIST -> AListVfs(s, alistFactory(s))
            }
        }
    }

    fun config(id: String): SourceConfig? = configs[id]
    fun all(): List<SourceConfig> = configs.values.toList()

    /** Source id of a library URL, or null. */
    fun sourceIdOf(url: String): String? {
        if (url.startsWith("alist://")) return url.substring(8).substringBefore('/')
        if (url.regionMatches(0, "smb://", 0, 6, ignoreCase = true)) {
            // Same host and share; when several sources share them, the one with the longest library folder wins.
            return configs.values
                .filter { it.type == SourceConfig.Type.SMB && url.startsWith(shareUrl(it), ignoreCase = true) }
                .maxByOrNull { if (url.startsWith(it.rootUrl(), ignoreCase = true)) it.rootUrl().length else 0 }?.id
        }
        return null
    }

    fun shareUrl(s: SourceConfig): String = "smb://" + SourceConfig.cleanHost(s.host) + "/" + SourceConfig.trimSlashes(s.share) + "/"

    fun forUrl(url: String): Vfs {
        val id = sourceIdOf(url) ?: throw IOException("No library source for this address")
        return vfs[id] ?: throw IOException("Library source is not available")
    }

    fun forSource(id: String): Vfs? = vfs[id]

    fun readAll(url: String, maxBytes: Int): ByteArray = try {
        forUrl(url).readAll(url, maxBytes)
    } catch (e: IOException) {
        throw e
    } catch (t: Throwable) {
        throw IOException(t.message ?: t.javaClass.simpleName, t)
    }

    fun exists(url: String): Boolean = try {
        forUrl(url).exists(url)
    } catch (e: IOException) {
        throw e
    } catch (t: Throwable) {
        throw IOException(t.message ?: t.javaClass.simpleName, t)
    }
}

/**
 * SMB share through jcifs-ng (SMB1…SMB 3.1.1). Every handle is closed.
 *
 * Nothing is created in the constructor: building a jcifs-ng context resolves the local host name
 * (NameServiceClientImpl.initCache → InetAddress.getLocalHost), which Android forbids on the main thread
 * (NetworkOnMainThreadException). Contexts are built on first use, which is always on a background thread, and every
 * operation refuses to run on the main thread with a readable error instead of crashing.
 *
 * Connection fallbacks, tried in order and remembered once one works:
 * standard negotiation (SMB1 request offering SMB2/3), then SMB2/3-only negotiation (for servers that reject the SMB1
 * request), and for guest access additionally an anonymous (null) session.
 */
class SmbVfs(val source: SourceConfig) : Vfs {
    private val guest = source.user.isBlank()
    private val candidates: List<Lazy<CIFSContext>> = buildList {
        add(lazy { buildContext(source.domain, source.user, source.password, smb2Only = false, anonymous = false) })
        add(lazy { buildContext(source.domain, source.user, source.password, smb2Only = true, anonymous = false) })
        if (guest) {
            add(lazy { buildContext("", "", "", smb2Only = false, anonymous = true) })
            add(lazy { buildContext("", "", "", smb2Only = true, anonymous = true) })
        }
    }
    @Volatile private var active = 0

    /** The context that last worked (built on first use; never call on the main thread). */
    val context: CIFSContext get() {
        checkNotMain()
        return candidates[active].value
    }

    /** Runs {@code op} with the working context, trying the fallbacks on negotiation / guest-login failures. */
    fun <T> withContext(retry: Boolean = true, op: (CIFSContext) -> T): T {
        checkNotMain()
        var last: Throwable? = null
        for (i in active until candidates.size) {
            try {
                val r = op(candidates[i].value)
                if (i != active) active = i
                return r
            } catch (t: Throwable) {
                last = t
                if (!retry || !Errors.smbRetryable(t, guest)) break
            }
        }
        val t = last ?: IOException("SMB connection failed")
        throw if (t is IOException) t else IOException(Errors.detail(t), t)
    }

    /** Opens the file with the working context and closes it afterwards. */
    fun <T> withFile(url: String, retry: Boolean = true, op: (SmbFile) -> T): T = withContext(retry) { ctx -> SmbFile(url, ctx).use(op) }

    fun file(url: String) = SmbFile(url, context)

    override fun list(dirUrl: String): List<Entry> = withContext { ctx ->
        val out = ArrayList<Entry>()
        SmbFile(dirUrl, ctx).use { dir ->
            for (c in dir.listFiles()) {
                try {
                    c.use {
                        val name = c.name
                        val isDir = name.endsWith("/")
                        val clean = name.trimEnd('/')
                        val size = if (isDir) 0 else c.length()
                        val mod = if (isDir) 0 else c.lastModified()
                        out.add(Entry(clean, c.path, isDir, size, mod))
                    }
                } catch (e: Exception) {
                    // One unreadable entry (broken link, no permission) must not hide the rest of the folder.
                }
            }
        }
        out
    }

    override fun readAll(url: String, maxBytes: Int): ByteArray = withFile(url) { f -> f.inputStream.use { readLimited(it, maxBytes) } }

    override fun exists(url: String): Boolean = withFile(url) { it.exists() }

    override fun open(url: String, offset: Long): InputStream = withContext { ctx ->
        val f = SmbFile(url, ctx)
        val raf = try {
            jcifs.smb.SmbRandomAccessFile(f, "r").also { it.seek(offset) }
        } catch (t: Throwable) {
            f.close()
            throw t
        }
        object : InputStream() {
            @Volatile private var closed = false
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xFF
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (closed) -1 else raf.read(b, off, len)
            override fun close() {
                if (closed) return
                closed = true
                try { raf.close() } catch (t: Throwable) { } finally { try { f.close() } catch (t: Throwable) { } }
            }
        }
    }

    override fun length(url: String): Long = withFile(url) { it.length() }

    companion object {
        fun buildContext(domain: String, user: String, password: String, smb2Only: Boolean = false, anonymous: Boolean = false): CIFSContext {
            val p = Properties()
            if (smb2Only) {
                p.setProperty("jcifs.smb.client.minVersion", "SMB202")
                p.setProperty("jcifs.smb.client.useSMB2Negotiation", "true")
            } else {
                p.setProperty("jcifs.smb.client.minVersion", "SMB1")
            }
            p.setProperty("jcifs.smb.client.maxVersion", "SMB311")
            p.setProperty("jcifs.smb.client.connTimeout", "10000")
            p.setProperty("jcifs.smb.client.responseTimeout", "30000")
            p.setProperty("jcifs.smb.client.soTimeout", "60000")
            p.setProperty("jcifs.smb.client.dfs.disabled", "true")
            p.setProperty("jcifs.resolveOrder", "DNS,BCAST")
            val base = BaseContext(PropertyConfiguration(p))
            return when {
                anonymous -> base.withAnonymousCredentials()
                user.isBlank() -> base.withGuestCrendentials()
                else -> base.withCredentials(NtlmPasswordAuthenticator(domain.trim(), user.trim(), password))
            }
        }

        private fun checkNotMain() {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                throw IOException("SMB access on the main thread is not allowed")
            }
        }
    }
}

/** AList (or OpenList) server, read side. URLs: {@code alist://<sourceId>/path/inside/alist}. */
class AListVfs(val source: SourceConfig, val client: AListClient) : Vfs {
    private val signs = ConcurrentHashMap<String, String>()

    fun pathOf(url: String): String {
        val rest = url.substring(8).substringAfter('/', "")
        return "/" + rest.trimEnd('/')
    }

    fun urlOf(path: String, dir: Boolean): String {
        val p = path.trim('/')
        return "alist://${source.id}/" + p + if (dir && p.isNotEmpty()) "/" else ""
    }

    override fun list(dirUrl: String): List<Entry> {
        val dir = pathOf(dirUrl)
        return client.list(dir).map { it ->
            val child = (if (dir == "/") "" else dir) + "/" + it.name
            if (!it.dir && it.sign.isNotEmpty()) signs[child] = it.sign
            Entry(it.name, urlOf(child, it.dir), it.dir, if (it.dir) 0 else it.size, it.modified)
        }
    }

    /** Fresh playable {@code /d/} link (asks the server for the current sign; never a cloud drive raw_url). */
    fun playUrl(url: String): String {
        val path = pathOf(url)
        val it = client.get(path)
        if (it.sign.isNotEmpty()) signs[path] = it.sign
        return client.downloadUrl(path, it.sign)
    }

    /** Like [playUrl] but reuses the sign seen in the last listing (no extra request per episode). */
    fun playUrlFast(url: String): String {
        val path = pathOf(url)
        return signs[path]?.let { client.downloadUrl(path, it) } ?: playUrl(url)
    }

    override fun readAll(url: String, maxBytes: Int): ByteArray {
        val path = pathOf(url)
        return try {
            client.download(path, signs[path], maxBytes)
        } catch (e: AListException) {
            if (e.kind != AListException.Kind.AUTH && e.kind != AListException.Kind.FORBIDDEN) throw e
            val it = client.get(path)
            if (it.sign.isNotEmpty()) signs[path] = it.sign
            client.download(path, it.sign, maxBytes)
        }
    }

    override fun exists(url: String): Boolean = try {
        client.get(pathOf(url)); true
    } catch (e: AListException) {
        if (e.kind == AListException.Kind.NOT_FOUND) false else throw e
    }

    override fun open(url: String, offset: Long): InputStream = client.openRange(playUrl(url), offset)

    override fun length(url: String): Long = client.get(pathOf(url)).size
}

fun readLimited(input: InputStream, max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(32 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > max) throw IOException("File too large")
    }
    return out.toByteArray()
}
