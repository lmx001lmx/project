package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.ImageModelConfig
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Shared by all chapters rendered by one pipeline. Acquire only after resolving the actual call's route. */
internal class ComicImagePermits {
    private val gptFamily = Semaphore(2)
    private val routes = ConcurrentHashMap<Route, Semaphore>()
    private data class Route(val provider: String, val endpoint: String, val model: String, val limit: Int)

    suspend fun <T> withRoute(config: ImageModelConfig?, generate: suspend () -> T): T {
        if (config == null) return generate()
        val route = Route(config.providerType.id, config.baseUrl.trimEnd('/'), config.modelName.trim().lowercase(),
            config.effectiveMaxConcurrency())
        val permits = routes.getOrPut(route) { Semaphore(route.limit) }
        return permits.withPermit {
            if (config.gptImageGeneration() != null || "sunburst" in route.model || "gpt-image" in route.model) {
                gptFamily.withPermit { generate() }
            } else {
                generate()
            }
        }
    }
}
