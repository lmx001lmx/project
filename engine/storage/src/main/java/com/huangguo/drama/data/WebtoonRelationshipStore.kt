package com.huangguo.drama.data

import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale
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
 * 话末自动提炼的跨章关系卡更新提案，需经作者点击采纳后写回正式关系卡。
 */
@Serializable
data class RelationshipUpdateProposal(
    val id: String = "rprop_${UUID.randomUUID().toString().take(8)}",
    val projectId: String,
    val sourceEpisodeNumber: Int,
    val characterAId: String = "",
    val characterAName: String,
    val characterBId: String = "",
    val characterBName: String,
    val suggestedStage: RelationshipIntimacyStage? = null,
    val suggestedPowerDynamic: RelationshipPowerDynamic? = null,
    val suggestedAddressAToB: String = "",
    val suggestedAddressBToA: String = "",
    val reason: String,
    val evidenceQuote: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 项目级顶通创作偏好的轻量持久化快照（关系状态卡 + 整场张力阶梯预设 + 待审更新提案），零 Room 迁移。
 */
@Serializable
data class ProjectWebtoonScriptState(
    val projectId: String,
    val tensionArcPreset: WebtoonTensionArcPreset = WebtoonTensionArcPreset.AUTO,
    val relationships: List<WebtoonRelationshipCard> = emptyList(),
    val pendingProposals: List<RelationshipUpdateProposal> = emptyList(),
    val autoLockProposals: Boolean = false,
    val archivedProposals: List<RelationshipUpdateProposal> = emptyList()
)

private val relationshipJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

internal const val RELATIONSHIP_DIR = "webtoon_relationships"
private const val MAX_RELATIONSHIP_CARDS = 48
private const val MAX_PENDING_PROPOSALS = 64
private const val MAX_ARCHIVED_PROPOSALS = 200

private fun legacySanitizeWebtoonRelationshipProjectId(projectId: String): String =
    projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }

internal fun sanitizeWebtoonRelationshipProjectId(projectId: String): String {
    val trimmed = projectId.trim().ifBlank { "default" }
    val cleaned = trimmed.replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_').take(40).ifBlank { "project" }
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(trimmed.toByteArray(Charsets.UTF_8))
        .take(4)
        .joinToString("") { byte -> "%02x".format(Locale.US, byte) }
    return "${cleaned}_$hash"
}

internal fun legacyRelationshipStateFile(baseDir: File, projectId: String): File {
    val legacyId = legacySanitizeWebtoonRelationshipProjectId(projectId)
    val dir = File(baseDir, RELATIONSHIP_DIR)
    return File(dir, "$legacyId.json")
}

fun relationshipStateFile(baseDir: File, projectId: String): File {
    val safeId = sanitizeWebtoonRelationshipProjectId(projectId)
    val dir = File(baseDir, RELATIONSHIP_DIR)
    return File(dir, "$safeId.json")
}

fun DramaRepository.relationshipStateFile(projectId: String): File =
    relationshipStateFile(primarySidecarStoreDir(), projectId).also { it.parentFile?.mkdirs() }

private fun decodeProjectWebtoonScriptStateFile(file: File): ProjectWebtoonScriptState =
    try {
        relationshipJson.decodeFromString<ProjectWebtoonScriptState>(file.readText(Charsets.UTF_8))
    } catch (err: Exception) {
        val bak = backupCorruptSidecarFile(file)
        throw IllegalStateException("跨章关系状态文件损坏（已备份至 ${bak.name}）：${err.message}", err)
    }

fun readProjectWebtoonScriptState(file: File, projectId: String): ProjectWebtoonScriptState {
    val canonicalName = "${sanitizeWebtoonRelationshipProjectId(projectId)}.json"
    val legacyFile = if (file.name == canonicalName && file.parentFile != null) {
        File(file.parentFile, "${legacySanitizeWebtoonRelationshipProjectId(projectId)}.json").takeIf { it != file }
    } else null
    return ProjectSidecarRegistry.withCanonicalPathLock(file) {
        if (file.exists()) {
            return@withCanonicalPathLock decodeProjectWebtoonScriptStateFile(file)
        }
        if (legacyFile != null && legacyFile.exists()) {
            val legacyState = ProjectSidecarRegistry.withCanonicalPathLock(legacyFile) {
                decodeProjectWebtoonScriptStateFile(legacyFile)
            }
            if (legacyState.projectId.isBlank() || legacyState.projectId == projectId) {
                return@withCanonicalPathLock legacyState
            }
        }
        ProjectWebtoonScriptState(projectId = projectId)
    }
}

fun writeProjectWebtoonScriptState(file: File, state: ProjectWebtoonScriptState) {
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        file.parentFile?.mkdirs()
        val pendingKept = state.pendingProposals.take(MAX_PENDING_PROPOSALS)
        val pendingOverflow = state.pendingProposals.drop(MAX_PENDING_PROPOSALS)
        val mergedArchived = (pendingOverflow + state.archivedProposals)
            .distinctBy { it.id }
            .take(MAX_ARCHIVED_PROPOSALS)
        val trimmed = state.copy(
            relationships = state.relationships.take(MAX_RELATIONSHIP_CARDS),
            pendingProposals = pendingKept,
            archivedProposals = mergedArchived
        )
        val tmp = File(file.parentFile, ".${file.name}.${java.util.UUID.randomUUID()}.tmp")
        try {
            java.io.FileOutputStream(tmp).use { fos ->
                fos.write(relationshipJson.encodeToString(trimmed).toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }
    }
}

suspend fun DramaRepository.deleteProjectWebtoonScriptState(projectId: String): Boolean =
    withContext(Dispatchers.IO) {
        val file = relationshipStateFile(projectId)
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val deleted = !file.exists() || file.delete()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            if (tmp.exists()) runCatching { tmp.delete() }
            deleted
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

/**
 * 将当前同框角色的跨章关系状态卡转译为精简的视觉站位、距离与视线线索，供生图提示词直接消费。
 */
fun formatRelationshipVisualDirectives(
    cards: List<WebtoonRelationshipCard>,
    activeCharacterNames: Collection<String>,
    aliasesByCanonicalName: Map<String, Collection<String>> = emptyMap()
): String {
    if (cards.isEmpty() || activeCharacterNames.size < 2) return ""
    val canonicalNames = aliasesByCanonicalName.keys.mapTo(mutableSetOf()) { it.trim().lowercase(Locale.ROOT) }
    val owners = mutableMapOf<String, MutableSet<String>>()
    for ((name, aliases) in aliasesByCanonicalName) {
        val key = name.trim().lowercase(Locale.ROOT)
        if (key.isBlank()) continue
        for (alias in aliases) owners.getOrPut(alias.trim().lowercase(Locale.ROOT)) { mutableSetOf() }.add(key)
    }
    fun resolve(raw: String): String? {
        val key = raw.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return null
        if (key in canonicalNames) return key
        val candidates = owners[key] ?: return key
        return candidates.singleOrNull()
    }
    val activeSet = activeCharacterNames.mapNotNull(::resolve).toSet()
    if (activeSet.size < 2) return ""
    val matched = cards.filter { card ->
        val first = resolve(card.characterAName)
        val second = resolve(card.characterBName)
        first != null && second != null && first != second && first in activeSet && second in activeSet
    }
    if (matched.isEmpty()) return ""
    return matched.joinToString("\n") { card ->
        val nameA = card.characterAName.trim()
        val nameB = card.characterBName.trim()
        val stageCue = when (card.intimacyStage) {
            RelationshipIntimacyStage.STRANGERS ->
                "保持礼貌社交距离（约一臂以上），肢体姿态克制平行，目光短暂试探后自然错开"
            RelationshipIntimacyStage.TENSE_RIVALRY ->
                "近中距离对峙站位，肩线绷紧略微倾斜，视线锋利交锋不退让"
            RelationshipIntimacyStage.AMBIGUOUS_HEAT ->
                "半步以内暧昧近距，衣袖或指尖将触未触，目光拉丝停顿带微红张力"
            RelationshipIntimacyStage.BOUNDARY_CROSSED ->
                "越界贴近距离，明显身体倾靠或轻扣手腕/肩颈，视线低垂锁死对方轮廓"
            RelationshipIntimacyStage.DEEP_ENTANGLEMENT ->
                "极近依偎或紧贴构图，碎发与衣褶自然交叠，双眸深沉胶着带强烈情绪羁绊"
        }
        val powerCue = when (card.powerDynamic) {
            RelationshipPowerDynamic.EQUAL ->
                "${nameA}与${nameB}平视均势构图，身位与镜头占比均衡"
            RelationshipPowerDynamic.A_DOMINANT ->
                "${nameA}居高/前倾主导压迫，${nameB}略微后仰或仰视承接，视线由${nameA}向下锁定"
            RelationshipPowerDynamic.B_DOMINANT ->
                "${nameB}居高/前倾主导压迫，${nameA}略微后仰或仰视承接，视线由${nameB}向下锁定"
            RelationshipPowerDynamic.SHIFTING ->
                "${nameA}与${nameB}呈攻守反转张力，一方反客为主逼近或微拽对方衣领，眼神交错拉扯"
        }
        "关系站位(${nameA}×${nameB})：$stageCue；$powerCue。"
    }
}

suspend fun DramaRepository.formatRelationshipVisualDirectives(
    projectId: String,
    activeCharacterNames: Collection<String>
): String = withContext(Dispatchers.IO) {
    if (activeCharacterNames.size < 2) return@withContext ""
    val state = readProjectWebtoonScriptState(relationshipStateFile(projectId), projectId)
    val aliasesByCanonical = runCatching {
        dao.getCharacters(projectId).associate { it.name to it.toDomain().aliases }
    }.getOrDefault(emptyMap())
    com.huangguo.drama.data.formatRelationshipVisualDirectives(
        cards = state.relationships,
        activeCharacterNames = activeCharacterNames,
        aliasesByCanonicalName = aliasesByCanonical
    )
}

suspend fun DramaRepository.getProjectWebtoonScriptState(projectId: String): ProjectWebtoonScriptState =
    withContext(Dispatchers.IO) {
        readProjectWebtoonScriptState(relationshipStateFile(projectId), projectId)
    }

/**
 * 为漫画书库侧 `ComicScriptAdapter` 读取项目级顶通剧本上下文：
 * `(张力阶梯指导, 跨章关系状态卡, 角色说话指纹)`。
 */
suspend fun DramaRepository.readComicScriptDirectorContext(
    projectId: String,
    characters: List<com.huangguo.drama.domain.model.CharacterAsset>
): Triple<String, String, String> = withContext(Dispatchers.IO) {
    val state = readProjectWebtoonScriptState(relationshipStateFile(projectId), projectId)
    val tensionGuidance = state.tensionArcPreset.promptGuidance
    val relationshipBlock = formatRelationshipCardsForPrompt(state.relationships)
    val voiceBlock = runCatching {
        if (continuityV2Store.hasSnapshot(projectId)) {
            val profiles = continuityV2Store.loadSnapshot(projectId).characterProfiles.associateBy { it.characterId }
            DialogueProofreader.formatCharacterVoiceFingerprintsForPrompt(characters, profiles)
        } else ""
    }.getOrDefault("")
    Triple(tensionGuidance, relationshipBlock, voiceBlock)
}

suspend fun DramaRepository.updateProjectTensionArcPreset(
    projectId: String,
    preset: WebtoonTensionArcPreset
): ProjectWebtoonScriptState = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        val current = readProjectWebtoonScriptState(file, projectId)
        val updated = current.copy(tensionArcPreset = preset)
        writeProjectWebtoonScriptState(file, updated)
        updated
    }
}

suspend fun DramaRepository.upsertWebtoonRelationshipCard(
    projectId: String,
    card: WebtoonRelationshipCard
): List<WebtoonRelationshipCard> = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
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
}

suspend fun DramaRepository.deleteWebtoonRelationshipCard(
    projectId: String,
    cardId: String
): List<WebtoonRelationshipCard> = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        val current = readProjectWebtoonScriptState(file, projectId)
        val nextList = current.relationships.filterNot { it.id == cardId }
        writeProjectWebtoonScriptState(file, current.copy(relationships = nextList))
        nextList
    }
}

suspend fun DramaRepository.appendRelationshipUpdateProposals(
    projectId: String,
    proposals: List<RelationshipUpdateProposal>
): List<RelationshipUpdateProposal> = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    if (proposals.isEmpty()) return@withContext readProjectWebtoonScriptState(file, projectId).pendingProposals
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        val current = readProjectWebtoonScriptState(file, projectId)
        val existingKeys = current.pendingProposals.map { "${it.sourceEpisodeNumber}|${it.characterAName}|${it.characterBName}|${it.reason}" }.toSet()
        val fresh = proposals.filter { "${it.sourceEpisodeNumber}|${it.characterAName}|${it.characterBName}|${it.reason}" !in existingKeys }
        val combined = fresh + current.pendingProposals
        val nextPending = combined.take(MAX_PENDING_PROPOSALS)
        val overflow = combined.drop(MAX_PENDING_PROPOSALS)
        val nextArchived = (overflow + current.archivedProposals).distinctBy { it.id }.take(MAX_ARCHIVED_PROPOSALS)
        writeProjectWebtoonScriptState(file, current.copy(pendingProposals = nextPending, archivedProposals = nextArchived))
        nextPending
    }
}

suspend fun DramaRepository.acceptRelationshipProposal(
    projectId: String,
    proposalId: String
): ProjectWebtoonScriptState = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        val current = readProjectWebtoonScriptState(file, projectId)
        val proposal = current.pendingProposals.firstOrNull { it.id == proposalId } ?: return@withCanonicalPathLock current
        val matchIdx = current.relationships.indexOfFirst { card ->
            val idMatch = proposal.characterAId.isNotBlank() && proposal.characterBId.isNotBlank() &&
                ((card.characterAId == proposal.characterAId && card.characterBId == proposal.characterBId) ||
                    (card.characterAId == proposal.characterBId && card.characterBId == proposal.characterAId))
            val nameMatch = (card.characterAName.equals(proposal.characterAName, true) && card.characterBName.equals(proposal.characterBName, true)) ||
                (card.characterAName.equals(proposal.characterBName, true) && card.characterBName.equals(proposal.characterAName, true))
            idMatch || nameMatch
        }
        val updatedCards = if (matchIdx >= 0) {
            val old = current.relationships[matchIdx]
            val swapped = if (proposal.characterAId.isNotBlank() && old.characterAId.isNotBlank()) {
                old.characterAId != proposal.characterAId
            } else {
                !old.characterAName.equals(proposal.characterAName, true)
            }
            val merged = old.copy(
                intimacyStage = proposal.suggestedStage ?: old.intimacyStage,
                powerDynamic = proposal.suggestedPowerDynamic ?: old.powerDynamic,
                addressAToB = (if (swapped) proposal.suggestedAddressBToA else proposal.suggestedAddressAToB).ifBlank { old.addressAToB },
                addressBToA = (if (swapped) proposal.suggestedAddressAToB else proposal.suggestedAddressBToA).ifBlank { old.addressBToA },
                crossedBoundariesNote = listOf(old.crossedBoundariesNote.trim(), "第${proposal.sourceEpisodeNumber}话：${proposal.reason}")
                    .filter { it.isNotBlank() }.distinct().joinToString("；").take(160),
                updatedAt = System.currentTimeMillis()
            )
            current.relationships.toMutableList().apply { set(matchIdx, merged) }
        } else {
            listOf(
                WebtoonRelationshipCard(
                    projectId = projectId,
                    characterAId = proposal.characterAId,
                    characterAName = proposal.characterAName,
                    characterBId = proposal.characterBId,
                    characterBName = proposal.characterBName,
                    intimacyStage = proposal.suggestedStage ?: RelationshipIntimacyStage.AMBIGUOUS_HEAT,
                    powerDynamic = proposal.suggestedPowerDynamic ?: RelationshipPowerDynamic.EQUAL,
                    addressAToB = proposal.suggestedAddressAToB,
                    addressBToA = proposal.suggestedAddressBToA,
                    crossedBoundariesNote = "第${proposal.sourceEpisodeNumber}话：${proposal.reason}"
                )
            ) + current.relationships
        }.take(MAX_RELATIONSHIP_CARDS)
        val nextState = current.copy(
            relationships = updatedCards,
            pendingProposals = current.pendingProposals.filterNot { it.id == proposalId }
        )
        writeProjectWebtoonScriptState(file, nextState)
        nextState
    }
}

suspend fun DramaRepository.updateProjectAutoLockRelationships(
    projectId: String,
    enabled: Boolean
): ProjectWebtoonScriptState = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        val current = readProjectWebtoonScriptState(file, projectId)
        val updated = current.copy(autoLockProposals = enabled)
        writeProjectWebtoonScriptState(file, updated)
        updated
    }
}

/**
 * 批量连载模式下自动锁死高置信度关系更新提案（仅单调升级亲密阶段、写入明确称呼变化，绝不倒退）。
 */
suspend fun DramaRepository.autoApplyHighConfidenceProposals(
    projectId: String,
    proposals: List<RelationshipUpdateProposal>
): ProjectWebtoonScriptState = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        var current = readProjectWebtoonScriptState(file, projectId)
        if (proposals.isEmpty()) return@withCanonicalPathLock current
        val cards = current.relationships.toMutableList()
        val leftovers = mutableListOf<RelationshipUpdateProposal>()
        for (proposal in proposals) {
            val hasAddressChange = proposal.suggestedAddressAToB.isNotBlank() || proposal.suggestedAddressBToA.isNotBlank()
            val matchIdx = cards.indexOfFirst { card ->
                (card.characterAName.equals(proposal.characterAName, true) && card.characterBName.equals(proposal.characterBName, true)) ||
                    (card.characterAName.equals(proposal.characterBName, true) && card.characterBName.equals(proposal.characterAName, true))
            }
            val isMonotonicUpgrade = proposal.suggestedStage != null &&
                (matchIdx < 0 || proposal.suggestedStage.ordinal > cards[matchIdx].intimacyStage.ordinal)
            if (!hasAddressChange && !isMonotonicUpgrade) {
                leftovers += proposal
                continue
            }
            if (matchIdx >= 0) {
                val old = cards[matchIdx]
                val swapped = !old.characterAName.equals(proposal.characterAName, true)
                val nextStage = if (proposal.suggestedStage != null && proposal.suggestedStage.ordinal > old.intimacyStage.ordinal) {
                    proposal.suggestedStage
                } else old.intimacyStage
                cards[matchIdx] = old.copy(
                    intimacyStage = nextStage,
                    powerDynamic = proposal.suggestedPowerDynamic ?: old.powerDynamic,
                    addressAToB = (if (swapped) proposal.suggestedAddressBToA else proposal.suggestedAddressAToB).ifBlank { old.addressAToB },
                    addressBToA = (if (swapped) proposal.suggestedAddressAToB else proposal.suggestedAddressBToA).ifBlank { old.addressBToA },
                    crossedBoundariesNote = listOf(old.crossedBoundariesNote.trim(), "第${proposal.sourceEpisodeNumber}话(自动)：${proposal.reason}")
                        .filter { it.isNotBlank() }.distinct().joinToString("；").take(160),
                    updatedAt = System.currentTimeMillis()
                )
            } else {
                cards.add(
                    0,
                    WebtoonRelationshipCard(
                        projectId = projectId,
                        characterAId = proposal.characterAId,
                        characterAName = proposal.characterAName,
                        characterBId = proposal.characterBId,
                        characterBName = proposal.characterBName,
                        intimacyStage = proposal.suggestedStage ?: RelationshipIntimacyStage.AMBIGUOUS_HEAT,
                        powerDynamic = proposal.suggestedPowerDynamic ?: RelationshipPowerDynamic.EQUAL,
                        addressAToB = proposal.suggestedAddressAToB,
                        addressBToA = proposal.suggestedAddressBToA,
                        crossedBoundariesNote = "第${proposal.sourceEpisodeNumber}话(自动)：${proposal.reason}"
                    )
                )
            }
        }
        val existingKeys = current.pendingProposals.map { "${it.sourceEpisodeNumber}|${it.characterAName}|${it.characterBName}|${it.reason}" }.toSet()
        val freshLeftovers = leftovers.filter { "${it.sourceEpisodeNumber}|${it.characterAName}|${it.characterBName}|${it.reason}" !in existingKeys }
        val combinedPending = freshLeftovers + current.pendingProposals
        current = current.copy(
            relationships = cards.take(MAX_RELATIONSHIP_CARDS),
            pendingProposals = combinedPending.take(MAX_PENDING_PROPOSALS),
            archivedProposals = (combinedPending.drop(MAX_PENDING_PROPOSALS) + current.archivedProposals)
                .distinctBy { it.id }
                .take(MAX_ARCHIVED_PROPOSALS)
        )
        writeProjectWebtoonScriptState(file, current)
        current
    }
}

suspend fun DramaRepository.dismissRelationshipProposal(
    projectId: String,
    proposalId: String
): ProjectWebtoonScriptState = withContext(Dispatchers.IO) {
    val file = relationshipStateFile(projectId)
    ProjectSidecarRegistry.withCanonicalPathLock(file) {
        val current = readProjectWebtoonScriptState(file, projectId)
        val dismissed = current.pendingProposals.firstOrNull { it.id == proposalId }
        val nextState = current.copy(
            pendingProposals = current.pendingProposals.filterNot { it.id == proposalId },
            archivedProposals = (listOfNotNull(dismissed) + current.archivedProposals)
                .distinctBy { it.id }
                .take(MAX_ARCHIVED_PROPOSALS)
        )
        writeProjectWebtoonScriptState(file, nextState)
        nextState
    }
}

/**
 * 话末跨章关系卡更新提案提炼器（纯 Kotlin）：
 * 根据本章 `continuityDelta` 称呼变更与亲密越界对白/画面线索，生成待确认更新建议。
 */
object WebtoonRelationshipProposalEngine {
    private val FORMAL_SUFFIX = Regex("(?:总|先生|小姐|老师|教授|经理|老板|大人|前辈|师兄|师姐|殿下|少爷|夫人)$")
    private val INTIMATE_PREFIX = Regex("^(?:阿|小)")
    private val BOUNDARY_CROSS_REGEX = Regex("吻|亲吻|拥吻|抱紧|相拥|同床|留下来|别走|表白|喜欢你|爱你|越界|喘息|滚烫")

    fun extractProposals(
        projectId: String,
        episodeNumber: Int,
        existingCards: List<WebtoonRelationshipCard>,
        chapterEvents: ChapterContinuityEvents?,
        shots: List<StoryboardShot>,
        characterNameById: Map<String, String> = emptyMap()
    ): List<RelationshipUpdateProposal> {
        val proposals = mutableListOf<RelationshipUpdateProposal>()

        // 1) 从本章 RELATIONSHIP_ADDRESS 事件提炼称呼滑动与阶段升级建议
        val addrEvents = chapterEvents?.events.orEmpty()
            .filter { it.category == ContinuityV2Category.RELATIONSHIP_ADDRESS && it.visualTag.isNotBlank() && it.slotSuffix.isNotBlank() }
        for (ev in addrEvents) {
            val speakerName = ev.subjectName.ifBlank { characterNameById[ev.subjectId].orEmpty() }.trim()
            val targetName = characterNameById[ev.slotSuffix]?.trim().orEmpty().ifBlank { ev.slotSuffix.trim() }
            if (speakerName.isEmpty() || targetName.isEmpty() || speakerName == targetName) continue
            val newAddr = ev.visualTag.trim()
            val card = existingCards.firstOrNull {
                (it.characterAName.equals(speakerName, true) && it.characterBName.equals(targetName, true)) ||
                    (it.characterAName.equals(targetName, true) && it.characterBName.equals(speakerName, true))
            }
            val swapped = card != null && !card.characterAName.equals(speakerName, true)
            val prevAddr = if (card == null) "" else if (swapped) card.addressBToA else card.addressAToB
            if (prevAddr.equals(newAddr, ignoreCase = true)) continue
            val becameIntimate = (prevAddr.isNotBlank() && FORMAL_SUFFIX.containsMatchIn(prevAddr) && !FORMAL_SUFFIX.containsMatchIn(newAddr)) ||
                INTIMATE_PREFIX.containsMatchIn(newAddr)
            val suggestedStage = when {
                card == null && becameIntimate -> RelationshipIntimacyStage.AMBIGUOUS_HEAT
                card != null && becameIntimate && card.intimacyStage.ordinal < RelationshipIntimacyStage.BOUNDARY_CROSSED.ordinal ->
                    RelationshipIntimacyStage.BOUNDARY_CROSSED
                else -> null
            }
            val reason = when {
                prevAddr.isNotBlank() && suggestedStage != null ->
                    "称呼由「$prevAddr」滑向「$newAddr」，建议升级为「${suggestedStage.label}」"
                prevAddr.isNotBlank() ->
                    "称呼由「$prevAddr」变更为「$newAddr」"
                suggestedStage != null ->
                    "出现亲密称呼「$newAddr」，建议建立/升级关系为「${suggestedStage.label}」"
                else ->
                    "新增互称「$newAddr」"
            }
            proposals += RelationshipUpdateProposal(
                projectId = projectId,
                sourceEpisodeNumber = episodeNumber,
                characterAId = if (swapped) card?.characterAId.orEmpty() else ev.subjectId,
                characterAName = if (swapped) card!!.characterAName else speakerName,
                characterBId = if (swapped) ev.subjectId else ev.slotSuffix,
                characterBName = if (swapped) card!!.characterBName else targetName,
                suggestedStage = suggestedStage,
                suggestedAddressAToB = if (swapped) "" else newAddr,
                suggestedAddressBToA = if (swapped) newAddr else "",
                reason = reason,
                evidenceQuote = ev.evidenceQuote.take(80)
            )
        }

        // 2) 从本章双人同框镜头提炼亲密越界阶段升级建议
        for (card in existingCards) {
            if (card.intimacyStage.ordinal >= RelationshipIntimacyStage.BOUNDARY_CROSSED.ordinal) continue
            val alreadyProposed = proposals.any {
                (it.characterAName.equals(card.characterAName, true) && it.characterBName.equals(card.characterBName, true)) &&
                    it.suggestedStage != null
            }
            if (alreadyProposed) continue
            val hitShot = shots.firstOrNull { shot ->
                val names = shot.characterIds.mapNotNull { characterNameById[it] }
                val hasBoth = (card.characterAId.isNotBlank() && card.characterBId.isNotBlank() &&
                    card.characterAId in shot.characterIds && card.characterBId in shot.characterIds) ||
                    (names.any { it.equals(card.characterAName, true) } && names.any { it.equals(card.characterBName, true) })
                hasBoth && BOUNDARY_CROSS_REGEX.containsMatchIn("${shot.visualPrompt} ${shot.dialogue}")
            }
            if (hitShot != null) {
                val cue = BOUNDARY_CROSS_REGEX.find("${hitShot.visualPrompt} ${hitShot.dialogue}")?.value.orEmpty()
                proposals += RelationshipUpdateProposal(
                    projectId = projectId,
                    sourceEpisodeNumber = episodeNumber,
                    characterAId = card.characterAId,
                    characterAName = card.characterAName,
                    characterBId = card.characterBId,
                    characterBName = card.characterBName,
                    suggestedStage = RelationshipIntimacyStage.BOUNDARY_CROSSED,
                    reason = "第${hitShot.shotIndex}镜出现「$cue」等越界互动，建议升级为「越界亲密」",
                    evidenceQuote = hitShot.dialogue.ifBlank { hitShot.visualPrompt }.take(80)
                )
            }
        }
        return proposals.distinctBy { "${it.characterAName}|${it.characterBName}|${it.suggestedStage}|${it.suggestedAddressAToB}|${it.suggestedAddressBToA}" }.take(8)
    }
}
