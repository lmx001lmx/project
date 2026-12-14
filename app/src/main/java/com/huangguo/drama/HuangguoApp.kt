package com.huangguo.drama

import android.app.Application
import com.huangguo.drama.agent.ComicCallBudget
import kotlinx.coroutines.currentCoroutineContext
import android.content.Context
import android.os.Build
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.huangguo.drama.agent.AgentContextCompactor
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentQualityBackend
import com.huangguo.drama.agent.AgentQualityInspector
import com.huangguo.drama.agent.inspectAgentBudget
import com.huangguo.drama.agent.currentAgentExports
import com.huangguo.drama.agent.AgentSessionStore
import com.huangguo.drama.agent.AgentSkillBackend
import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.agent.EpisodeQualitySnapshot
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.agent.NovelAgentSkillAndCheckTools
import com.huangguo.drama.agent.PreflightCheckEntry
import com.huangguo.drama.agent.PreflightCheckSnapshot
import com.huangguo.drama.agent.RepositoryNovelToolExecutor
import com.huangguo.drama.agent.RepositoryShotMediaRegenerator
import com.huangguo.drama.agent.SkillCatalogEntry
import com.huangguo.drama.agent.SkillDocument
import com.huangguo.drama.agent.SkillSaveInput
import kotlinx.coroutines.flow.first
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
import com.huangguo.drama.agent.NovelAgentComicToolExecutor
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicQualityGate
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.net.UnknownServiceException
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
    lateinit var agentSkillStore: AgentSkillStore
        private set
    lateinit var novelAgentClient: NovelAgentClient
        private set
    lateinit var comicBookStore: ComicBookStore
        private set
    lateinit var comicGenerationPipeline: ComicGenerationPipeline
        private set
    lateinit var novelAgentCore: NovelAgentCore
        private set

    internal fun getRepositoryOrNull(): DramaRepository? =
        if (::repository.isInitialized) repository else null

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .callFactory { networkClient }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(COIL_MEMORY_CACHE_PERCENT)
                    .build()
            }
            .allowRgb565(true)
            .build()
    }

    // Coil can initialize before onCreate. Share the same connection pool and policy either way.
    internal val networkClient by lazy {
        OkHttpClient.Builder()
            .lanOnlyCleartext()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        installUncaughtCrashLogger()

        database = DramaDatabase.build(this)
        val configStore = SecureConfigStore(this)
        val okHttpClient = networkClient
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
            appContext = this,
            roomDatabase = database
        )
        if (::ttsHelper.isInitialized) {
            runCatching { ttsHelper.release() }
        }
        ttsHelper = DramaTtsHelper(this)

        agentModelSlotStore = AgentModelSlotStore(filesDir, deferInitialRead = true)
        agentModelSlotStore.markBootstrapPending()
        configStore.bindAgentSlots(agentModelSlotStore)
        agentSessionStore = AgentSessionStore(filesDir)
        agentSkillStore = AgentSkillStore(File(filesDir, "agent_skills"))
        novelAgentClient = NovelAgentClient(httpClient = okHttpClient)
        val agentClient = novelAgentClient
        comicBookStore = ComicBookStore(filesDir)
        val comicReferenceUploader: suspend (File) -> String? = { file ->
            val hostCfg = configStore.getImageHostConfig()
            if (repository.isImageHostReady(hostCfg)) {
                runCatchingCancellable { imageHostUploader.uploadImage(hostCfg, file) }.getOrNull()
            } else {
                null
            }
        }
        comicGenerationPipeline = ComicGenerationPipeline(
            comicStore = comicBookStore,
            llmBackend = novelAgentClient,
            panelImageGenerator = { panel, artStyle, referencePaths, outputFile ->
                val task = checkNotNull(currentCoroutineContext()[ComicCallBudget]) { "漫画任务缺少工程预算" }
                val activeImageConfig = repository.resolveImageConfigForProject(task.projectId)
                ComicGenerationPipeline.createImageServicePanelGenerator(
                    imageGenerationService = imageService,
                    imageConfig = activeImageConfig,
                    referenceImageUploader = comicReferenceUploader
                )(panel, artStyle, referencePaths, outputFile)
            },
            referenceImageUploader = comicReferenceUploader,
            budgetRepository = repository,
            projectActiveCheck = { pid ->
                currentCoroutineContext()[ComicCallBudget]?.let { task ->
                    check(task.projectId == pid) { "漫画工程不匹配" }
                    task.verify()
                }
            }
        )
        val skillBackend = object : AgentSkillBackend {
            override suspend fun listSkills(includeDisabled: Boolean): List<SkillCatalogEntry> =
                agentSkillStore.listSkills()
                    .filter { includeDisabled || it.enabled }
                    .map { s ->
                        SkillCatalogEntry(
                            name = s.name,
                            displayName = s.title,
                            description = s.description,
                            enabled = s.enabled,
                            builtIn = s.builtIn
                        )
                    }

            override suspend fun loadSkill(name: String): SkillDocument? =
                agentSkillStore.getSkill(name)?.let { s ->
                    SkillDocument(
                        name = s.name,
                        displayName = s.title,
                        description = s.description,
                        markdownContent = s.body,
                        enabled = s.enabled,
                        builtIn = s.builtIn
                    )
                }

            override suspend fun saveSkill(input: SkillSaveInput): SkillDocument {
                val saved = agentSkillStore.saveSkill(
                    name = input.name,
                    title = input.displayName,
                    description = input.description,
                    body = input.markdownContent,
                    enabled = input.enabled
                ).getOrThrow()
                return SkillDocument(
                    name = saved.name,
                    displayName = saved.title,
                    description = saved.description,
                    markdownContent = saved.body,
                    enabled = saved.enabled,
                    builtIn = saved.builtIn
                )
            }
        }
        val qualityBackend = object : AgentQualityBackend {
            override suspend fun preflightCheck(projectId: String): PreflightCheckSnapshot {
                val projects = repository.projectsFlow.first()
                val project = projects.firstOrNull { it.id == projectId }
                val chars = if (project != null) repository.observeCharacters(project.id).first() else emptyList()
                val scenes = if (project != null) repository.observeScenes(project.id).first() else emptyList()
                val availMb = runCatching { filesDir.usableSpace / (1024L * 1024L) }.getOrNull()
                val report = AgentQualityInspector.inspectProductionPreflight(
                    registry = agentModelSlotStore.registryState.value,
                    configuredKeyAliases = agentModelSlotStore.configuredKeyAliasesState.value,
                    project = project,
                    characters = chars,
                    scenes = scenes,
                    availableStorageMb = availMb,
                    budgetIssues = repository.inspectAgentBudget(projectId, novelAgentCore.sessionState.value)
                )
                return PreflightCheckSnapshot(
                    passed = report.ready,
                    summary = report.summary,
                    items = report.issues.map { issue ->
                        PreflightCheckEntry(
                            category = issue.code,
                            name = issue.targetId.ifBlank { issue.code },
                            status = issue.severity,
                            detail = issue.message,
                            blocking = issue.severity == AgentQualityInspector.SEVERITY_BLOCKER
                        )
                    },
                    recommendations = report.issues.map { it.suggestedAction }.filter { it.isNotBlank() }.distinct()
                )
            }

            override suspend fun inspectEpisodeQuality(
                projectId: String,
                episodeId: String?,
                chapterNumber: Int?
            ): EpisodeQualitySnapshot {
                val episodes = if (projectId.isNotBlank()) {
                    repository.observeEpisodes(projectId).first()
                } else {
                    emptyList()
                }
                val episode = when {
                    !episodeId.isNullOrBlank() -> episodes.firstOrNull { it.id == episodeId }
                    chapterNumber != null -> episodes.firstOrNull { it.episodeNumber == chapterNumber }
                    else -> episodes.lastOrNull()
                } ?: return EpisodeQualitySnapshot(
                    episodeId = episodeId.orEmpty(),
                    chapterNumber = chapterNumber,
                    passed = false,
                    score = 0,
                    summary = "未找到目标章节，请先确认 project_id 或先导入小说解析章节。"
                )
                val shots = repository.observeEpisodeShots(episode.id).first()
                val report = AgentQualityInspector.inspectEpisodeQuality(
                    episode = episode,
                    shots = shots,
                    verifyLocalFiles = true
                )
                val exportedValid = currentAgentExports(projectId, listOf(episode), shots).isNotEmpty()
                return EpisodeQualitySnapshot(
                    episodeId = report.episodeId,
                    chapterNumber = report.episodeNumber,
                    episodeTitle = episode.title,
                    passed = report.readyToAssemble,
                    score = report.score,
                    totalShots = report.totalShots,
                    completedShots = report.shotsWithVideo,
                    missingKeyframeShotIds = report.missingKeyframeShotIds,
                    missingVideoShotIds = report.missingVideoShotIds,
                    missingAudioShotIds = report.missingAudioShotIds,
                    failedShotIds = report.failedShotIds,
                    exportedVideoPath = episode.exportedVideoPath,
                    exportedVideoValid = exportedValid,
                    summary = report.summary,
                    issues = report.issues.map { "[${it.severity}] ${it.message}" },
                    repairSuggestions = report.issues.map { it.suggestedAction }.filter { it.isNotBlank() }.distinct()
                )
            }
        }
        val skillAndCheckTools = NovelAgentSkillAndCheckTools(
            skillBackend = skillBackend,
            qualityBackend = qualityBackend,
            shotRegenerator = RepositoryShotMediaRegenerator(repository)
        )
        val comicQualityGate = ComicQualityGate(llmBackend = novelAgentClient)
        val comicToolExecutor = NovelAgentComicToolExecutor(
            repository = repository,
            modelSlotStore = agentModelSlotStore,
            comicBookStore = comicBookStore,
            comicGenerationPipeline = comicGenerationPipeline,
            qualityGate = comicQualityGate
        )
        val agentToolExecutor = RepositoryNovelToolExecutor(
            repository = repository,
            modelSlotStore = agentModelSlotStore,
            agentClient = agentClient,
            skillAndCheckTools = skillAndCheckTools,
            comicToolExecutor = comicToolExecutor
        )
        novelAgentCore = NovelAgentCore(
            modelSlotStore = agentModelSlotStore,
            sessionStore = agentSessionStore,
            llmBackend = agentClient,
            toolExecutor = agentToolExecutor,
            budgetRepository = repository,
            skillCatalogProvider = { agentSkillStore.buildActiveSkillsCatalogPrompt() },
            contextCompactor = { messages, projectTitle ->
                AgentContextCompactor.compact(messages = messages, projectTitle = projectTitle).messages
            }
        )
        val initialAgentSessionId = novelAgentCore.sessionState.value.sessionId
        appScope.launch { novelAgentCore.observeApprovalPolicy() }
        appScope.launch {
            try {
                runCatching { agentModelSlotStore.bootstrapFromLegacyConfig(configStore) }
            } finally {
                agentModelSlotStore.completeBootstrap()
            }
            runCatching { novelAgentCore.restoreLatestSessionIfAvailable(initialAgentSessionId) }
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

// Application interceptors run once per call. Network interceptors also see OkHttp follow-ups.
internal fun OkHttpClient.Builder.lanOnlyCleartext() = apply {
    if (interceptors().none { it is LanOnlyCleartextInterceptor }) addInterceptor(LanOnlyCleartextInterceptor())
    if (networkInterceptors().none { it is LanOnlyCleartextInterceptor }) addNetworkInterceptor(LanOnlyCleartextInterceptor())
}

internal class LanOnlyCleartextInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!url.isHttps) {
            val peer = chain.connection()?.socket()?.inetAddress
            if (!isLanOrLocalHost(url.host) || (peer != null && !peer.isLoopbackAddress &&
                    !peer.isSiteLocalAddress && !peer.isLinkLocalAddress &&
                    !(peer.address.size == 16 && (peer.address[0].toInt() and 0xfe) == 0xfc))) {
                throw UnknownServiceException(
                "Cleartext HTTP to public host '${url.host}' is blocked by LanOnlyCleartextInterceptor. " +
                    "Use https:// for public endpoints or a loopback/LAN address."
                )
            }
        }
        val response = chain.proceed(request)
        if (response.isRedirect) {
            val target = response.header("Location")?.let(url::resolve)
            if (target != null && !target.isHttps && !isLanOrLocalHost(target.host)) {
                response.close()
                throw UnknownServiceException("Cleartext HTTP redirect to a public host is blocked. Use https:// instead.")
            }
        }
        return response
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
