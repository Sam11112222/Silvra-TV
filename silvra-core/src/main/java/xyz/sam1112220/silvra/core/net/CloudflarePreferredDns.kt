package xyz.sam1112220.silvra.core.net

import okhttp3.Dns
import java.net.InetAddress
import java.util.Locale

/**
 * Immutable routing table: the hostnames of AList / OpenList servers marked "Behind Cloudflare Proxy" and the
 * preferred Cloudflare IP they should connect to (null = optimisation off).
 */
class PreferredRouting(hosts: Collection<String>, private val ip: ByteArray?) {
    val hosts: Set<String> = hosts.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

    val active: Boolean get() = ip != null && hosts.isNotEmpty()

    /**
     * The preferred IP labelled with the original [hostname], or null when this host is not routed. Keeping the
     * hostname on the InetAddress is what keeps TLS SNI, certificate checks and the Host header on the domain.
     */
    fun addressFor(hostname: String): InetAddress? {
        val b = ip ?: return null
        if (hostname.lowercase(Locale.ROOT) !in hosts) return null
        return InetAddress.getByAddress(hostname, b)
    }

    companion object {
        val NONE = PreferredRouting(emptySet(), null)
    }
}

/**
 * OkHttp DNS that answers with the Cloudflare preferred IP for routed hostnames only. Everything else (TMDB,
 * subtitles, the cloud-drive hosts AList redirects to, unmarked servers) and every host while the optimisation is off
 * goes to [fallback], normally the system resolver. The request URL is never rewritten.
 */
class CloudflarePreferredDns(private val routing: () -> PreferredRouting, private val fallback: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val preferred = try { routing().addressFor(hostname) } catch (t: Throwable) { null }
        return if (preferred != null) listOf(preferred) else fallback.lookup(hostname)
    }
}
