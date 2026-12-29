package com.huangguo.drama.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 跨章双人亲密关系阶段。
 */
@Serializable
enum class RelationshipIntimacyStage(val label: String) {
    STRANGERS("初识试探"),
    TENSE_RIVALRY("拉扯博弈"),
    AMBIGUOUS_HEAT("暧昧升温"),
    BOUNDARY_CROSSED("越界亲密"),
    DEEP_ENTANGLEMENT("深度纠缠")
}

/**
 * 双人互动权力位势。
 */
@Serializable
enum class RelationshipPowerDynamic(val label: String) {
    EQUAL("势均力敌"),
    A_DOMINANT("角色A主导"),
    B_DOMINANT("角色B主导"),
    SHIFTING("攻守反转")
}

/**
 * 跨章双人关系状态卡：记录当前亲密度、权力位势、互称与已突破边界，
 * 避免多话连载时 LLM 失忆退回生分敬语或错误位势。
 */
@Serializable
data class WebtoonRelationshipCard(
    val id: String = "rel_${UUID.randomUUID().toString().take(8)}",
    val projectId: String,
    val characterAId: String = "",
    val characterAName: String,
    val characterBId: String = "",
    val characterBName: String,
    val intimacyStage: RelationshipIntimacyStage = RelationshipIntimacyStage.AMBIGUOUS_HEAT,
    val powerDynamic: RelationshipPowerDynamic = RelationshipPowerDynamic.EQUAL,
    val addressAToB: String = "",
    val addressBToA: String = "",
    val crossedBoundariesNote: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * 项目级顶通创作偏好的轻量持久化快照（关系状态卡 + 整场张力阶梯预设），零 Room 迁移。
 */
@Serializable
data class ProjectWebtoonScriptState(
    val projectId: String,
    val tensionArcPreset: WebtoonTensionArcPreset = WebtoonTensionArcPreset.AUTO,
    val relationships: List<WebtoonRelationshipCard> = emptyList()
)

private val relationshipJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

private const val RELATIONSHIP_DIR = "webtoon_relationships"
private const val MAX_RELATIONSHIP_CARDS = 24

private fun DramaRepository.relationshipStateFile(projectId: String): File {
    val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }
    val dir = File(primarySidecarStoreDir(), RELATIONSHIP_DIR).apply { mkdirs() }
    return File(dir, "$safeId.json")
}

internal fun readProjectWebtoonScriptState(file: File, projectId: String): ProjectWebtoonScriptState {
    if (!file.exists()) return ProjectWebtoonScriptState(projectId = projectId)
    return runCatching {
        relationshipJson.decodeFromString<ProjectWebtoonScriptState>(file.readText(Charsets.UTF_8))
    }.getOrDefault(ProjectWebtoonScriptState(projectId = projectId))
}

internal fun writeProjectWebtoonScriptState(file: File, state: ProjectWebtoonScriptState) {
    file.parentFile?.mkdirs()
    val trimmed = state.copy(relationships = state.relationships.take(MAX_RELATIONSHIP_CARDS))
    val tmp = File(file.parentFile, "${file.name}.tmp")
    tmp.writeText(relationshipJson.encodeToString(trimmed), Charsets.UTF_8)
    if (!tmp.renameTo(file)) {
        tmp.copyTo(file, overwrite = true)
        tmp.delete()
    }
}

/**
 * 将双人关系状态卡格式化为剧本/单镜改写可用的强约束上下文块（不含任何敏感/禁用词）。
 */
fun formatRelationshipCardsForPrompt(cards: List<WebtoonRelationshipCard>): String {
    val valid = cards.filter { it.characterAName.isNotBlank() && it.characterBName.isNotBlank() }
    if (valid.isEmpty()) return ""
    return buildString {
        appendLine("【跨章人物关系状态卡（必须严格承接，不得无故退回生分敬语或颠倒位势）】")
        valid.forEach { card ->
            append("- ${card.characterAName.trim()} × ${card.characterBName.trim()}：阶段「${card.intimacyStage.label}」｜位势「${card.powerDynamic.label}」")
            val addrParts = buildList {
                if (card.addressAToB.isNotBlank()) add("${card.characterAName.trim()}称对方「${card.addressAToB.trim()}」")
                if (card.addressBToA.isNotBlank()) add("${card.characterBName.trim()}称对方「${card.addressBToA.trim()}」")
            }
            if (addrParts.isNotEmpty()) {
                append("｜互称：${addrParts.joinToString("，")}")
            }
            if (card.crossedBoundariesNote.isNotBlank()) {
                append("｜已突破边界：${card.crossedBoundariesNote.trim()}")
            }
            appendLine()
        }
    }.trim()
}

suspend fun DramaRepository.getProjectWebtoonScriptState(projectId: String): ProjectWebtoonScriptState =
    withContext(Dispatchers.IO) {
        readProjectWebtoonScriptState(relationshipStateFile(projectId), projectId)
    }

suspend fun DramaRepository.updateProjectTensionArcPreset(
    projectId: String,
    preset: WebtoonTensionArcPreset
): ProjectWebtoonScriptState = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    val current = readProjectWebtoonScriptState(file, projectId)
    val updated = current.copy(tensionArcPreset = preset)
    writeProjectWebtoonScriptState(file, updated)
    updated
}

suspend fun DramaRepository.upsertWebtoonRelationshipCard(
    projectId: String,
    card: WebtoonRelationshipCard
): List<WebtoonRelationshipCard> = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    val current = readProjectWebtoonScriptState(file, projectId)
    val cleanCard = card.copy(
        id = card.id.ifBlank { "rel_${UUID.randomUUID().toString().take(8)}" },
        projectId = projectId,
        characterAName = card.characterAName.trim(),
        characterBName = card.characterBName.trim(),
        addressAToB = card.addressAToB.trim(),
        addressBToA = card.addressBToA.trim(),
        crossedBoundariesNote = card.crossedBoundariesNote.trim(),
        updatedAt = System.currentTimeMillis()
    )
    val remaining = current.relationships.filterNot { it.id == cleanCard.id }
    val nextList = (listOf(cleanCard) + remaining).take(MAX_RELATIONSHIP_CARDS)
    writeProjectWebtoonScriptState(file, current.copy(relationships = nextList))
    nextList
}

suspend fun DramaRepository.deleteWebtoonRelationshipCard(
    projectId: String,
    cardId: String
): List<WebtoonRelationshipCard> = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    val current = readProjectWebtoonScriptState(file, projectId)
    val nextList = current.relationships.filterNot { it.id == cardId }
    writeProjectWebtoonScriptState(file, current.copy(relationships = nextList))
    nextList
}
