package app.e6reels

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.room.Room
import app.e6reels.data.AppDb
import app.e6reels.data.E621Api
import app.e6reels.data.LikedStore
import app.e6reels.data.MIGRATION_1_2
import app.e6reels.data.MIGRATION_2_3
import app.e6reels.data.MIGRATION_3_4
import app.e6reels.data.MIGRATION_4_5
import androidx.media3.datasource.DefaultDataSource
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit
import app.e6reels.data.Prefs
import app.e6reels.data.buildMediaClient
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import java.io.File

@UnstableApi
class Container(context: Context) {
    val mediaClient = buildMediaClient()
    val api = E621Api(mediaClient)
    val prefs = Prefs(context)
    val db = Room.databaseBuilder(context, AppDb::class.java, "e6reels.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
        .build()

    /**
     * Videos get their own HTTP/1.1 client with its own connection pool. On the shared HTTP/2 connection,
     * the preloaded videos that stop reading (their buffer is full) keep their streams open, and their unread
     * bytes count against the one flow-control window of the whole connection: enough of them and the video
     * on screen (and every image) stops receiving data. Separate connections can't block each other.
     */
    val videoClient: OkHttpClient = mediaClient.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .build()

    /**
     * Opens the connections to the media server while the app starts, in parallel with everything else.
     * A fresh connection costs 0.4-0.85 s more than an open one (measured), which the first image and the
     * first video used to pay. The CDN has no rate limit, and any answer (even an error) leaves the connection open.
     */
    fun warmUp() {
        for (client in listOf(mediaClient, videoClient)) {
            client.newCall(Request.Builder().url("https://static1.e621.net/robots.txt").head().build()).enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) = Unit
                    override fun onResponse(call: Call, response: Response) = response.close()
                },
            )
        }
    }

    /** Liked media kept on the phone, so likes survive the post being deleted on e621. */
    val likedStore = LikedStore(context, mediaClient)

    private val videoCache = SimpleCache(
        File(context.cacheDir, "video"),
        LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
        StandaloneDatabaseProvider(context),
    )

    val cacheDataSourceFactory: CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(videoCache)
        // DefaultDataSource also opens file:// (liked media kept on the phone); http goes to the video client
        .setUpstreamDataSourceFactory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory(videoClient)))
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
}

@androidx.annotation.OptIn(UnstableApi::class)
class E6App : Application(), ImageLoaderFactory {
    lateinit var container: Container
        private set

    override fun onCreate() {
        super.onCreate()
        container = Container(this)
        container.warmUp()
        // After a switch between Wi-Fi and mobile data, open connections may point at the old network and
        // only fail after a 10 s timeout: drop them so the next request opens a fresh one.
        val connectivity = getSystemService(ConnectivityManager::class.java)
        connectivity?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            override fun onAvailable(network: Network) {
                if (current != null && current != network) {
                    container.mediaClient.connectionPool.evictAll()
                    container.videoClient.connectionPool.evictAll()
                }
                current = network
            }
        })
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(container.mediaClient)
        .components {
            if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
        }
        .crossfade(true)
        // e621's files never change at a given URL (it is the file's hash), so the disk copy is always good:
        // don't let the CDN's cache headers make Coil download an image again
        .respectCacheHeaders(false)
        .build()
}
