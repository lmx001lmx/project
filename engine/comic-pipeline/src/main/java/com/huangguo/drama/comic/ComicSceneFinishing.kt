package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.ImageModelFamily
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Use one immutable set of originals: a corrected panel must not become the next colour target. */
internal suspend fun harmonizeNewScenePanels(
    store: ComicBookStore,
    task: ComicBookStore.Task,
    staging: File,
    originals: List<ComicPanel>,
    families: Map<String, ImageModelFamily>
) = withContext(Dispatchers.IO) {
    val chapter = store.current(task)
    val previousPaths = originals.associate { it.id to it.imagePath }
    val eligible = chapter.panels.sortedBy { it.panelIndex }.filter {
        it.sceneName.isNotBlank() && !it.needsRedraw && it.isUsable() && it.recheckResult?.passed != false
    }
    for (panel in eligible) {
        currentCoroutineContext().ensureActive()
        val previous = previousPaths[panel.id] ?: continue
        if (previous == panel.imagePath) continue
        val candidates = eligible.filter { it.id == panel.id || ComicToneHarmonizer.canHarmonizePair(it, panel) }
        val index = ComicToneHarmonizer.selectBestReferencePanelIndex(candidates, modelFamilyByOverride = families)
        val reference = candidates[index]
        if (reference.id == panel.id) continue
        val output = File(staging, "tone_${UUID.randomUUID()}.png")
        val copy = ComicToneHarmonizer.harmonizeFileToReferenceCopy(File(panel.imagePath), File(reference.imagePath), output)
            ?: continue
        val metrics = ComicQualityGate.measureLocalStyleMetrics(copy, panel.lightingKey) ?: continue
        val issues = ComicQualityGate.evaluateLocalStyleIssues(
            panel, chapter.artStyle, metrics, chapter.tonePostProcess, fullPage = chapter.isFullPage(panel)
        )
        if (issues.any { it !in panel.recheckResult?.issues.orEmpty() }) continue
        currentCoroutineContext().ensureActive()
        store.commitPanel(task, panel, panel.copy(
            imagePath = copy.absolutePath, revision = panel.revision + 1, historyImagePaths = emptyList(),
            recheckResult = panel.recheckResult?.copy(localMetrics = metrics)
        ))
    }
}

internal fun ComicPanelReferences.withDroppedContext(
    all: List<ComicImageBinding>,
    kept: List<ComicImageBinding>
): ComicPanelReferences {
    val present = kept.map { it.kind to it.subject }.toSet()
    val anchors = all.distinctBy { it.kind to it.subject }.mapNotNull { binding ->
        val name = binding.subject.trim()
        if (name.isBlank() || (binding.kind to binding.subject) in present) return@mapNotNull null
        when (binding.kind) {
            ComicReferenceKind.SCENE -> {
                val scene = bible?.scenes?.firstOrNull { it.locked && it.sceneName.trim().equals(name, true) }
                "场景锁定[$name] ${scene?.buildSceneAnchor().orEmpty().ifBlank { "保持空间布局与环境一致" }}"
            }
            ComicReferenceKind.PROP -> {
                val prop = bible?.props?.firstOrNull { it.name.trim().equals(name, true) }
                "道具锁定[$name] ${prop?.prompt.orEmpty().trim().ifBlank { "保持造型与材质一致" }}"
            }
            else -> null
        }
    }
    return if (anchors.isEmpty()) this else copy(instructions = (anchors + instructions).distinct())
}
