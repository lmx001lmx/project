package com.huangguo.drama.work

import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.data.EngineStorageHost

interface EngineWorkerHost : EngineStorageHost {
    val comicGenerationPipeline: ComicGenerationPipeline
    val novelAgentClient: NovelAgentClient
}

object EngineWorkerBridge {
    @Volatile
    var host: EngineWorkerHost? = null
}
