package xyz.sam1112220.silvra.tv

import android.app.Application
import android.net.Uri
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import okio.Buffer
import xyz.sam1112220.silvra.core.vfs.Sources
import xyz.sam1112220.silvra.tv.remote.RemoteForeground
import xyz.sam1112220.silvra.tv.remote.RemoteService

/**
 * Application. With every toggle off (fresh install) only the library cache and SMB sources are prepared; the remote
 * receiver, LibVLC and the poster API start only when their toggles are on.
 */
class TvApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        // Context only (no I/O); the preferred-IP DNS stays idle unless an AList server is marked as behind Cloudflare.
        xyz.sam1112220.silvra.core.net.CloudflareIp.attach(this)
        Library.init(this)
        // In-app updater (GitHub Releases of this app's repository, see UpdateConfig). No I/O here.
        xyz.sam1112220.silvra.core.update.Updater.configure(this, UpdateConfig.source, Library.userAgent, "$packageName.updates")
        if (Features.isOn(this, Features.REMOTE)) {
            RemoteForeground.install(this, null)
            RemoteService.sync(this)
        }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        // Shared client: http(s) artwork uses the same DNS (Cloudflare preferred IP for marked servers) and pool.
        .okHttpClient { xyz.sam1112220.silvra.core.Http.client() }
        .components { add(LibraryImageFetcher.Factory()) }
        .crossfade(true)
        .build()
}

/** Coil fetcher for posters on SMB ({@code smb://}) and AList ({@code alist://}): read only, cached by Coil. */
class LibraryImageFetcher(private val url: String, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bytes = Sources.readAll(url, 10 * 1024 * 1024)
        return SourceResult(ImageSource(Buffer().write(bytes), options.context), null, DataSource.NETWORK)
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == "smb" || data.scheme == "alist") LibraryImageFetcher(data.toString(), options) else null
    }
}
