package com.example

import android.app.Application
import com.example.data.db.NamaoDatabase
import com.example.data.prefs.SecureTokenStore
import com.example.data.prefs.SettingsDataStore
import com.example.service.CookieRepository
import com.example.service.DownloadCoordinator
import com.example.service.ExtractionCacheManager
import com.example.service.MediaExtractorService
import com.example.service.MdmNativeEngine
import com.example.service.MediaStoreWriter
import com.example.service.SegmentedDownloadEngine
import com.example.service.TelegramUploadService
import com.example.service.YtDlpDownloadEngine
import com.example.service.YtDlpExtractorService
import com.example.service.YtDlpRuntime
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class AppContainer(application: Application) {
    private val ipv4FirstDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            return Dns.SYSTEM.lookup(hostname).sortedBy { addr ->
                if (addr is Inet4Address) 0 else 1
            }
        }
    }

    private val tunedSocketFactory = object : SocketFactory() {
        private val delegate = getDefault()
        private fun tune(socket: Socket): Socket = socket.apply {
            runCatching { tcpNoDelay = true }
            runCatching { receiveBufferSize = 512 * 1024 }
        }
        override fun createSocket(): Socket = tune(delegate.createSocket())
        override fun createSocket(host: String?, port: Int): Socket = tune(delegate.createSocket(host, port))
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            tune(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress?, port: Int): Socket = tune(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            tune(delegate.createSocket(address, port, localAddress, localPort))
    }

    val okHttpClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        OkHttpClient.Builder()
            .dns(ipv4FirstDns)
            .socketFactory(tunedSocketFactory)
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val database: NamaoDatabase by lazy { NamaoDatabase.build(application) }
    val settingsStore: SettingsDataStore by lazy { SettingsDataStore(application) }
    val secureStore: SecureTokenStore by lazy { SecureTokenStore(application) }
    val mediaStoreWriter: MediaStoreWriter by lazy { MediaStoreWriter(application) }

    val cookieRepository: CookieRepository by lazy {
        CookieRepository(
            accountDao = database.accountCookieDao(),
            secureStore = secureStore,
        )
    }

    val ytDlpExtractorService: YtDlpExtractorService by lazy {
        YtDlpExtractorService(application)
    }

    val mediaExtractorService: MediaExtractorService by lazy {
        MediaExtractorService(
            okHttpClient = okHttpClient,
            cookieRepository = cookieRepository,
            ytDlpService = ytDlpExtractorService,
        )
    }

    val extractionCacheManager: ExtractionCacheManager by lazy {
        ExtractionCacheManager(
            context = application,
            cacheDao = database.extractionCacheDao(),
        )
    }

    val telegramUploadService: TelegramUploadService by lazy {
        TelegramUploadService(
            context = application,
            okHttpClient = okHttpClient,
        )
    }

    val downloadEngine: SegmentedDownloadEngine by lazy {
        SegmentedDownloadEngine(
            okHttpClient = okHttpClient,
            segmentDao = database.segmentDao(),
        )
    }

    val mdmNativeEngine: MdmNativeEngine by lazy { MdmNativeEngine(application) }
    val ytDlpDownloadEngine: YtDlpDownloadEngine by lazy { YtDlpDownloadEngine(application) }

    val downloadCoordinator: DownloadCoordinator by lazy {
        DownloadCoordinator(
            context = application,
            downloadDao = database.downloadDao(),
            segmentDao = database.segmentDao(),
            settingsStore = settingsStore,
            secureStore = secureStore,
            cookieRepository = cookieRepository,
            engine = downloadEngine,
            mdmEngine = mdmNativeEngine,
            ytDlpDownloadEngine = ytDlpDownloadEngine,
            mediaStoreWriter = mediaStoreWriter,
            telegramService = telegramUploadService,
            mediaExtractorService = mediaExtractorService,
        )
    }
}

class NamaoApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Warm the embedded yt-dlp Python runtime off the main thread;
        // extraction degrades to built-in extractors until it is ready.
        YtDlpRuntime.start(this)
        // Warm the Rust mdm-engine (libnamao_mdm.so) off the main thread too.
        Thread { runCatching { container.mdmNativeEngine.ensureInit() } }.start()
    }
}
