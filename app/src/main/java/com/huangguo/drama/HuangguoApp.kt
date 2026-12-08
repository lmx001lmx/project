package com.huangguo.drama

import android.app.Application
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.remote.CustomRestVideoAdapter
import com.huangguo.drama.data.remote.DashScopeWanxAdapter
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.KlingVideoAdapter
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.MiniMaxHailuoAdapter
import com.huangguo.drama.data.remote.RunwayVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.data.remote.VolcengineSeedanceAdapter
import com.huangguo.drama.media.DramaTtsHelper
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class HuangguoApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: DramaDatabase
        private set
    lateinit var repository: DramaRepository
        private set
    lateinit var ttsHelper: DramaTtsHelper
        private set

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

        val synthesizer = LocalDramaVideoSynthesizer()
        val assembler = EpisodeVideoAssembler(this)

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
            exportsDir = exportsDir
        )
        ttsHelper = DramaTtsHelper(this)

        appScope.launch {
            repository.initializeSeedAndMedia()
        }
    }

    override fun onTerminate() {
        ttsHelper.release()
        super.onTerminate()
    }

    companion object {
        @Volatile
        lateinit var instance: HuangguoApp
            private set
    }
}
