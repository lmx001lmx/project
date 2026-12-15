package com.huangguo.drama.comic

import com.huangguo.drama.data.remote.BudgetExceededException
import kotlinx.coroutines.CancellationException

data class ComicCreationContextMaps(
    val characterPortraitMap: Map<String, String> = emptyMap(),
    val sceneReferenceMap: Map<String, String> = emptyMap(),
    val characterAppearanceAnchors: Map<String, String> = emptyMap(),
    val characterMultiAngleRefs: Map<String, List<String>> = emptyMap(),
    val sceneMultiAngleRefs: Map<String, List<String>> = emptyMap(),
    val sceneConsistencyAnchors: Map<String, String> = emptyMap(),
    val characterSeedMap: Map<String, Long> = emptyMap(),
    val seriesSeed: Long? = null
)

fun Throwable.rethrowComicStop() {
    if (this is BudgetExceededException || this is CancellationException || this is ComicResumeConflict ||
        this is ComicCheckpointException || this is Error) throw this
}
