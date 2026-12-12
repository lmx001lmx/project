package com.huangguo.drama

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSessionStore
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.agent.RepositoryNovelToolExecutor
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.purgeExpiredTrashedProjects
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.CustomRestVideoAdapter
import com.huangguo.drama.data.remote.DashScopeWanxAdapter
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.KlingVideoAdapter
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.MiniMaxHailuoAdapter
import com.huangguo.drama.data.remote.RunwayVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.data.remote.VolcengineSeedanceAdapter
import com.huangguo.drama.media.DramaTtsHelper
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.JianyingDraftExporter
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class HuangguoApp : Application(), ImageLoaderFactory {

    private val appExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught exception in appScope", throwable)
    }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appExceptionHandler)

    lateinit var database: DramaDatabase
        private set
    lateinit var repository: DramaRepository
        private set
    lateinit var ttsHelper: DramaTtsHelper
        private set
    lateinit var agentModelSlotStore: AgentModelSlotStore
        private set
    lateinit var agentSessionStore: AgentSessionStore
        private set
    lateinit var novelAgentCore: NovelAgentCore
        private set

    internal fun getRepositoryOrNull(): DramaRepository? =
        if (::repository.isInitialized) repository else null

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(COIL_MEMORY_CACHE_PERCENT)
                    .build()
            }
            .allowRgb565(true)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        installUncaughtCrashLogger()

        database = DramaDatabase.build(this)
        val configStore = SecureConfigStore(this)
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(LanOnlyCleartextInterceptor())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
        val httpSupport = HttpAdapterSupport(okHttpClient)

        val shotsDir = File(filesDir, "shots")
        val theaterCacheDir = File(filesDir, "theater_cache")
        val exportsDir = File(filesDir, "exports")
        val keyframesDir = File(filesDir, "keyframes")
        val audioDir = File(filesDir, "audio")
        val lipSyncDir = File(filesDir, "lipsync")

        val synthesizer = LocalDramaVideoSynthesizer()
        val assembler = EpisodeVideoAssembler(this)
        val mediaComposer = EpisodeMediaComposer(this)
        val jianyingExporter = JianyingDraftExporter()

        val imageService = ImageGenerationService(httpSupport, keyframesDir)
        val imageHostUploader = ImageHostUploader(okHttpClient)
        val cloudTtsService = CloudTtsService(okHttpClient, audioDir, context = this)
        val lipSyncService = LipSyncService(httpSupport, lipSyncDir)

        val adapters = listOf(
            VolcengineSeedanceAdapter(httpSupport),
            KlingVideoAdapter(httpSupport),
            MiniMaxHailuoAdapter(httpSupport),
            DashScopeWanxAdapter(httpSupport),
            RunwayVideoAdapter(httpSupport),
            CustomRestVideoAdapter(httpSupport),
            LocalDemoVideoAdapter(synthesizer, shotsDir)
        )
        val registry = VideoModelAdapterRegistry(adapters)
        val coordinator = VideoGenerationCoordinator(
            dao = database.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        val scriptGenerator = LlmScriptGenerator(httpSupport)

        repository = DramaRepository(
            dao = database.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            coordinator = coordinator,
            scriptGenerator = scriptGenerator,
            synthesizer = synthesizer,
            episodeAssembler = assembler,
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            imageService = imageService,
            imageHostUploader = imageHostUploader,
            cloudTtsService = cloudTtsService,
            lipSyncService = lipSyncService,
            mediaComposer = mediaComposer,
            jianyingExporter = jianyingExporter,
            keyframesDir = keyframesDir,
            appContext = this
        )
        if (::ttsHelper.isInitialized) {
            runCatching { ttsHelper.release() }
        }
        ttsHelper = DramaTtsHelper(this)

        agentModelSlotStore = AgentModelSlotStore(filesDir)
        agentModelSlotStore.markBootstrapPending()
        agentSessionStore = AgentSessionStore(filesDir)
        val agentClient = NovelAgentClient(httpClient = okHttpClient)
        val agentToolExecutor = RepositoryNovelToolExecutor(
            repository = repository,
            modelSlotStore = agentModelSlotStore,
            agentClient = agentClient
        )
        novelAgentCore = NovelAgentCore(
            modelSlotStore = agentModelSlotStore,
            sessionStore = agentSessionStore,
            llmBackend = agentClient,
            toolExecutor = agentToolExecutor,
            secureConfigStore = configStore
        )
        appScope.launch {
            try {
                runCatching { agentModelSlotStore.bootstrapFromLegacyConfig(configStore) }
            } finally {
                agentModelSlotStore.completeBootstrap()
            }
            runCatching { novelAgentCore.restoreLatestSessionIfAvailable() }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Failed to restore latest agent session", e)
                }
        }

        if (!Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            appScope.launch {
                try {
                    repository.initializeSeedAndMedia()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to initialize seed data and media", e)
                }
                runCatching { repository.purgeExpiredTrashedProjects(filesDir) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Failed to purge expired trashed projects", e)
                    }
            }
        }
    }

    private fun installUncaughtCrashLogger() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        if (previousHandler is CrashLogUncaughtExceptionHandler) {
            return
        }
        Thread.setDefaultUncaughtExceptionHandler(
            CrashLogUncaughtExceptionHandler(
                appFilesDir = filesDir,
                defaultHandler = previousHandler
            )
        )
    }

    override fun onTerminate() {
        runCatching { appScope.cancel() }
        if (::ttsHelper.isInitialized) {
            runCatching { ttsHelper.release() }
        }
        if (::database.isInitialized) {
            runCatching { database.close() }
        }
        super.onTerminate()
    }

    private class CrashLogUncaughtExceptionHandler(
        private val appFilesDir: File,
        private val defaultHandler: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {

        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            runCatching {
                val nowMs = System.currentTimeMillis()
                val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(nowMs))
                val report = buildString {
                    appendLine("Time: $timestamp")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine("Thread: ${thread.name}")
                    appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
                    appendLine(throwable.stackTraceToString())
                }
                writeSanitizedCrashLog(
                    appFilesDir = appFilesDir,
                    rawReport = report,
                    nowMs = nowMs
                )
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val TAG = "HuangguoApp"
        internal const val CRASH_LOG_FILE_NAME = "last_crash.log"
        internal const val CRASH_LOGS_DIR_NAME = "crash_logs"
        internal const val MAX_ROLLING_CRASH_LOGS = 5
        internal const val COIL_MEMORY_CACHE_PERCENT = 0.18
        private const val REDACTED_PLACEHOLDER = "***REDACTED***"

        private val BEARER_TOKEN_REGEX = Regex("""(?i)\b(Bearer\s+)[A-Za-z0-9._~+/=-]{4,}""")
        private val AUTH_KEY_HEADER_REGEX = Regex("""(?i)\b(Authorization\s*:\s*Key\s+)\S+""")
        private val SK_KEY_REGEX = Regex("""\bsk-[A-Za-z0-9_-]{6,}""")
        private val JSON_SECRET_REGEX = Regex(
            """(?i)("(?:x-api-key|api[_-]?key|access[_-]?token|refresh[_-]?token|token|secret|api[_-]?secret|client[_-]?secret|signature|authorization)"\s*:\s*")([^"\r\n]+)(")"""
        )
        private val KV_SECRET_REGEX = Regex(
            """(?i)\b(x-api-key|api[_-]?key|access[_-]?token|refresh[_-]?token|token|secret|api[_-]?secret|client[_-]?secret|signature)(\s*[:=]\s*)([^\s,&;'"\r\n#]+)"""
        )
        private val CRASH_LOG_NAME_REGEX = Regex("""^crash_(\d+)\.log$""")

        @Volatile
        lateinit var instance: HuangguoApp
            private set

        internal fun sanitizeCrashLog(raw: String): String {
            if (raw.isEmpty()) return raw
            return raw
                .let { BEARER_TOKEN_REGEX.replace(it, "$1$REDACTED_PLACEHOLDER") }
                .let { AUTH_KEY_HEADER_REGEX.replace(it, "$1$REDACTED_PLACEHOLDER") }
                .let { SK_KEY_REGEX.replace(it, "sk-$REDACTED_PLACEHOLDER") }
                .let { JSON_SECRET_REGEX.replace(it, "$1$REDACTED_PLACEHOLDER$3") }
                .let { KV_SECRET_REGEX.replace(it, "$1$2$REDACTED_PLACEHOLDER") }
        }

        internal fun writeSanitizedCrashLog(
            appFilesDir: File,
            rawReport: String,
            nowMs: Long = System.currentTimeMillis()
        ): File {
            val sanitized = sanitizeCrashLog(rawReport)
            if (!appFilesDir.exists()) {
                appFilesDir.mkdirs()
            }
            val crashLogsDir = File(appFilesDir, CRASH_LOGS_DIR_NAME)
            if (!crashLogsDir.exists()) {
                crashLogsDir.mkdirs()
            }
            val rollingFile = File(crashLogsDir, "crash_${nowMs}.log")
            rollingFile.writeText(sanitized, Charsets.UTF_8)

            // 兼容保留根目录下 last_crash.log
            File(appFilesDir, CRASH_LOG_FILE_NAME).writeText(sanitized, Charsets.UTF_8)

            // 滚动仅保留最近 5 份 crash_<ts>.log
            val logFiles = crashLogsDir.listFiles { file ->
                file.isFile && CRASH_LOG_NAME_REGEX.matches(file.name)
            }?.sortedWith(
                compareByDescending<File> { file ->
                    CRASH_LOG_NAME_REGEX.matchEntire(file.name)?.groupValues?.getOrNull(1)?.toLongOrNull()
                        ?: file.lastModified()
                }.thenByDescending { it.lastModified() }
            ).orEmpty()

            logFiles.drop(MAX_ROLLING_CRASH_LOGS).forEach { staleFile ->
                runCatching { staleFile.delete() }
            }
            return rollingFile
        }

        fun readLastCrashLog(context: Context): String {
            return runCatching {
                val file = File(context.filesDir, CRASH_LOG_FILE_NAME)
                if (file.exists() && file.isFile) {
                    file.readText(Charsets.UTF_8)
                } else {
                    ""
                }
            }.getOrDefault("")
        }

        fun clearLastCrashLog(context: Context): Boolean {
            return runCatching {
                val file = File(context.filesDir, CRASH_LOG_FILE_NAME)
                !file.exists() || file.delete()
            }.getOrDefault(false)
        }
    }
}

internal class LanOnlyCleartextInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (url.scheme.equals("http", ignoreCase = true) && !isLanOrLocalHost(url.host)) {
            throw IOException(
                "Cleartext HTTP to public host '${url.host}' is blocked by LanOnlyCleartextInterceptor. " +
                    "Use https:// for public endpoints or a loopback/LAN address."
            )
        }
        return chain.proceed(request)
    }

    companion object {
        internal fun isLanOrLocalUrl(rawUrl: String): Boolean {
            val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
            val scheme = parsed.scheme.lowercase(Locale.ROOT)
            return (scheme == "http" || scheme == "https") && isLanOrLocalHost(parsed.host)
        }

        internal fun isLanOrLocalHost(rawHost: String): Boolean {
            val host = rawHost.trim()
                .lowercase(Locale.ROOT)
                .removePrefix("[")
                .removeSuffix("]")
                .trimEnd('.')
            if (host.isEmpty()) return false
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1" ||
                host == "10.0.2.2" || host == "10.0.3.2"
            ) {
                return true
            }
            if (host.endsWith(".local") && host.length > ".local".length) {
                return true
            }
            val octets = parseIpv4Octets(host) ?: return false
            val a = octets[0]
            val b = octets[1]
            return a == 10 ||
                a == 127 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254)
        }

        private fun parseIpv4Octets(host: String): IntArray? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            val result = IntArray(4)
            for (i in 0 until 4) {
                val part = parts[i]
                if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) {
                    return null
                }
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                result[i] = value
            }
            return result
        }
    }
}
