package com.huangguo.drama

import android.app.Application
import android.os.Build
import android.util.Log
import com.huangguo.drama.data.DramaRepository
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
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class HuangguoApp : Application() {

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

    internal fun getRepositoryOrNull(): DramaRepository? =
        if (::repository.isInitialized) repository else null

    override fun onCreate() {
        super.onCreate()
        instance = this

        database = DramaDatabase.build(this)
        val configStore = SecureConfigStore(this)
        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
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
            keyframesDir = keyframesDir
        )
        if (::ttsHelper.isInitialized) {
            runCatching { ttsHelper.release() }
        }
        ttsHelper = DramaTtsHelper(this)

        if (!Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            appScope.launch {
                try {
                    repository.initializeSeedAndMedia()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to initialize seed data and media", e)
                }
            }
        }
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

    companion object {
        private const val TAG = "HuangguoApp"

        @Volatile
        lateinit var instance: HuangguoApp
            private set
    }
}
