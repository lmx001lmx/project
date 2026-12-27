package com.huangguo.drama.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.EpisodeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ContinuityStateStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(): Pair<ContinuityStateStore, File> {
        val dir = File(tempFolder.root, "continuity_ledger")
        return ContinuityStateStore(dir) to dir
    }

    private fun buildEpisode(
        projectId: String = "proj_1",
        episodeNumber: Int,
        title: String = "第${episodeNumber}集"
    ): EpisodeEntity = EpisodeEntity(
        id = "ep_${projectId}_$episodeNumber",
        projectId = projectId,
        episodeNumber = episodeNumber,
        title = title,
        synopsis = "剧情概要 $episodeNumber",
        hookEnding = "悬念结尾 $episodeNumber",
        exportedComicPath = "",
        exportedAt = 0L
    )

    @Test
    fun `crud operations persist to project sidecar file and handle corrupt json gracefully`() {
        val (store, dir) = newStore()
        assertTrue(store.listEntries("proj_1").isEmpty())

        val e1 = ContinuityEntry(
            id = "c1",
            projectId = "proj_1",
            category = ContinuityCategory.COSTUME,
            subjectName = "林默",
            description = "黑色长款风衣，领口微湿",
            startEpisodeIndex = 1,
            endEpisodeIndex = 3,
            isActive = true,
            updatedAtMs = 1000L
        )
        val e2 = ContinuityEntry(
            id = "c2",
            projectId = "proj_1",
            category = ContinuityCategory.INJURY_MAKEUP,
            subjectName = "林默",
            description = "左额头贴白色创可贴",
            startEpisodeIndex = 2,
            endEpisodeIndex = null,
            isActive = true,
            updatedAtMs = 2000L
        )

        store.upsertEntry(e1)
        val afterSecond = store.upsertEntry(e2)
        assertEquals(2, afterSecond.size)

        val expectedFile = File(dir, "continuity_proj_1.json")
        assertTrue("应按 continuity_<projectId>.json 命名落盘", expectedFile.isFile)
        assertFalse("原子写入后不应残留 .tmp 文件", File(dir, "continuity_proj_1.json.tmp").exists())

        // Update existing entry by id
        val updatedE1 = e1.copy(description = "深灰色破损风衣", endEpisodeIndex = 4, updatedAtMs = 3000L)
        val afterUpdate = store.upsertEntry(updatedE1)
        assertEquals(2, afterUpdate.size)
        assertEquals("深灰色破损风衣", afterUpdate.first { it.id == "c1" }.description)
        assertEquals(4, afterUpdate.first { it.id == "c1" }.endEpisodeIndex)

        // Delete entry
        val afterDelete = store.deleteEntry("proj_1", "c1")
        assertEquals(1, afterDelete.size)
        assertEquals("c2", afterDelete.single().id)
        assertNull(afterDelete.single().endEpisodeIndex)

        // replaceAll overwrites project entries
        store.replaceAll("proj_1", listOf(e1))
        assertEquals(listOf("c1"), store.listEntries("proj_1").map { it.id })

        // Project isolation
        assertTrue(store.listEntries("proj_other").isEmpty())

        // Corrupt file degrades safely to empty list
        expectedFile.writeText("{invalid json", Charsets.UTF_8)
        assertTrue(store.listEntries("proj_1").isEmpty())
    }

    @Test
    fun `active toggle persists without changing episode range or another project`() {
        val (store, dir) = newStore()
        val entry = ContinuityEntry(
            id = "costume",
            projectId = "proj_1",
            category = ContinuityCategory.COSTUME,
            subjectName = "林默",
            description = "深蓝西装",
            startEpisodeIndex = 2,
            endEpisodeIndex = 4,
            updatedAtMs = 1000L
        )
        store.upsertEntry(entry)
        val other = entry.copy(projectId = "proj_other", description = "白色衬衫")
        store.upsertEntry(other)

        assertTrue(store.setEntryActive("proj_1", entry.id, false))
        val reloaded = ContinuityStateStore(dir)
        val inactive = reloaded.listEntries("proj_1").single()
        assertEquals(entry.copy(isActive = false, updatedAtMs = inactive.updatedAtMs), inactive)
        assertTrue(reloaded.resolveActiveForEpisode("proj_1", 3).isEmpty())
        assertEquals(other, reloaded.listEntries("proj_other").single())
        assertFalse(reloaded.setEntryActive("proj_1", "missing", true))

        assertTrue(reloaded.setEntryActive("proj_1", entry.id, true))
        val enabled = ContinuityStateStore(dir)
        assertEquals(entry.id, enabled.resolveActiveForEpisode("proj_1", 4).single().id)
        assertTrue(enabled.resolveActiveForEpisode("proj_1", 5).isEmpty())
    }

    @Test
    fun `resolveActiveForEpisode filters by episode range active flag and involvedSubjects`() {
        val (store, _) = newStore()
        store.replaceAll(
            "proj_1",
            listOf(
                ContinuityEntry(
                    id = "costume_lin",
                    projectId = "proj_1",
                    category = ContinuityCategory.COSTUME,
                    subjectName = "林默",
                    description = "深蓝西装",
                    startEpisodeIndex = 1,
                    endEpisodeIndex = 3,
                    isActive = true
                ),
                ContinuityEntry(
                    id = "injury_lin_inactive",
                    projectId = "proj_1",
                    category = ContinuityCategory.INJURY_MAKEUP,
                    subjectName = "林默",
                    description = "已停用的旧伤",
                    startEpisodeIndex = 1,
                    endEpisodeIndex = 5,
                    isActive = false
                ),
                ContinuityEntry(
                    id = "prop_su",
                    projectId = "proj_1",
                    category = ContinuityCategory.PROP,
                    subjectName = "苏晚",
                    description = "随身携带银色怀表",
                    startEpisodeIndex = 2,
                    endEpisodeIndex = null,
                    isActive = true
                ),
                ContinuityEntry(
                    id = "weather_rain",
                    projectId = "proj_1",
                    category = ContinuityCategory.WEATHER_TIME,
                    subjectName = "全局",
                    description = "暴雨深夜，路面反光",
                    startEpisodeIndex = 2,
                    endEpisodeIndex = 4,
                    isActive = true
                ),
                ContinuityEntry(
                    id = "future_state",
                    projectId = "proj_1",
                    category = ContinuityCategory.LOCATION_STATE,
                    subjectName = "天台",
                    description = "护栏被撞断",
                    startEpisodeIndex = 5,
                    endEpisodeIndex = null,
                    isActive = true
                )
            )
        )

        // Episode 1: only costume_lin is active and in range
        val ep1All = store.resolveActiveForEpisode("proj_1", episodeIndex = 1)
        assertEquals(listOf("costume_lin"), ep1All.map { it.id })

        // Episode 2 without subject filter: costume_lin, prop_su, weather_rain
        val ep2All = store.resolveActiveForEpisode("proj_1", episodeIndex = 2)
        assertEquals(setOf("costume_lin", "prop_su", "weather_rain"), ep2All.map { it.id }.toSet())

        // Episode 2 with involvedSubjects = {"林默"}: keeps 林默 + WEATHER_TIME, excludes 苏晚
        val ep2LinOnly = store.resolveActiveForEpisode(
            projectId = "proj_1",
            episodeIndex = 2,
            involvedSubjects = setOf("林默")
        )
        assertEquals(listOf("costume_lin", "weather_rain"), ep2LinOnly.map { it.id })

        // Episode 4: costume_lin expired (end=3), prop_su (open-ended) & weather_rain (end=4) active
        val ep4All = store.resolveActiveForEpisode("proj_1", episodeIndex = 4)
        assertEquals(setOf("prop_su", "weather_rain"), ep4All.map { it.id }.toSet())
    }

    @Test
    fun `formatPromptDirectives builds structured bilingual lock block`() {
        val (store, _) = newStore()
        assertEquals("", store.formatPromptDirectives(emptyList()))

        val formatted = store.formatPromptDirectives(
            listOf(
                ContinuityEntry(
                    id = "p1",
                    projectId = "proj_1",
                    category = ContinuityCategory.COSTUME,
                    subjectName = "林默",
                    description = "黑色破损风衣",
                    startEpisodeIndex = 2,
                    endEpisodeIndex = 5
                ),
                ContinuityEntry(
                    id = "p2",
                    projectId = "proj_1",
                    category = ContinuityCategory.INJURY_MAKEUP,
                    subjectName = "林默",
                    description = "左眉骨创可贴",
                    startEpisodeIndex = 2,
                    endEpisodeIndex = null
                ),
                ContinuityEntry(
                    id = "p3",
                    projectId = "proj_1",
                    category = ContinuityCategory.WEATHER_TIME,
                    subjectName = "全局",
                    description = "暴雨夜色",
                    startEpisodeIndex = 3,
                    endEpisodeIndex = 3
                )
            )
        )

        assertTrue(formatted.contains("[CONTINUITY LOCK / 跨集连续性约束]"))
        assertTrue(formatted.contains("Costume (服装) | 林默: 黑色破损风衣 (Ep.2-5)"))
        assertTrue(formatted.contains("Injury/Makeup (伤妆) | 林默: 左眉骨创可贴 (Ep.2+)"))
        assertTrue(formatted.contains("Weather/Time (天气时间) | 全局: 暴雨夜色 (Ep.3)"))
    }

    @Test
    fun `detectContinuityWarnings flags conflicting active entries and invalid ranges`() {
        val (store, _) = newStore()
        store.replaceAll(
            "proj_1",
            listOf(
                ContinuityEntry(
                    id = "w1",
                    projectId = "proj_1",
                    category = ContinuityCategory.COSTUME,
                    subjectName = "林默",
                    description = "白色衬衫",
                    startEpisodeIndex = 1,
                    endEpisodeIndex = 3,
                    isActive = true
                ),
                ContinuityEntry(
                    id = "w2",
                    projectId = "proj_1",
                    category = ContinuityCategory.COSTUME,
                    subjectName = "林默",
                    description = "黑色皮夹克",
                    startEpisodeIndex = 2,
                    endEpisodeIndex = 4,
                    isActive = true
                ),
                ContinuityEntry(
                    id = "w3_inverted",
                    projectId = "proj_1",
                    category = ContinuityCategory.PROP,
                    subjectName = "苏晚",
                    description = "青铜钥匙",
                    startEpisodeIndex = 4,
                    endEpisodeIndex = 2,
                    isActive = true
                ),
                ContinuityEntry(
                    id = "w4_inactive",
                    projectId = "proj_1",
                    category = ContinuityCategory.COSTUME,
                    subjectName = "林默",
                    description = "停用的旧礼服",
                    startEpisodeIndex = 1,
                    endEpisodeIndex = 4,
                    isActive = false
                )
            )
        )

        val episodes = (1..4).map { buildEpisode(projectId = "proj_1", episodeNumber = it) }
        val warnings = store.detectContinuityWarnings("proj_1", episodes)

        // Should detect inverted range ERROR for w3_inverted
        assertTrue(
            warnings.any { it.severity == ContinuityStateStore.SEVERITY_ERROR && it.episodeIndex == 4 && it.title.contains("倒置") }
        )

        // Should merge consecutive COSTUME conflict for 林默 on episodes 2~3 into a single range warning
        val costumeConflicts = warnings.filter {
            it.severity == ContinuityStateStore.SEVERITY_WARNING && it.title.contains("服装")
        }
        assertEquals(1, costumeConflicts.size)
        assertEquals(2, costumeConflicts.single().episodeIndex)
        assertTrue(costumeConflicts.single().title.contains("第2~3集"))
        assertTrue(costumeConflicts.single().detail.contains("白色衬衫") && costumeConflicts.single().detail.contains("黑色皮夹克"))
        assertTrue(costumeConflicts.none { it.detail.contains("停用的旧礼服") })
    }

    @Test
    fun `extractRuleBasedCandidates extracts costume injury prop weather and location states offline`() {
        val (store, _) = newStore()
        val chapterText = """
            暴雨深夜，整座城市的霓虹倒映在湿滑的街道上。
            林默换上一件黑色风衣，紧握着那枚冰冷的U盘冲进走廊。
            他在搏斗中左肩受伤流血，匆忙用绷带包扎了一下。
            苏晚手持一把黑伞站在门口，身后仓库突然起火燃烧，玻璃碎了一地。
        """.trimIndent()

        val candidates = store.extractRuleBasedCandidates(
            projectId = "proj_1",
            episodeIndex = 3,
            chapterText = chapterText,
            characterNames = listOf("林默", "苏晚")
        )

        assertTrue(candidates.all { it.projectId == "proj_1" && it.startEpisodeIndex == 3 })
        assertTrue(
            candidates.filter {
                it.category == ContinuityCategory.WEATHER_TIME ||
                    it.category == ContinuityCategory.LOCATION_STATE ||
                    it.category == ContinuityCategory.PROP
            }.all { it.endEpisodeIndex == 3 }
        )
        assertTrue(
            candidates.filter { it.category == ContinuityCategory.COSTUME || it.category == ContinuityCategory.INJURY_MAKEUP }
                .all { it.endEpisodeIndex == null }
        )

        assertTrue(
            "应抽取出天气时间候选",
            candidates.any { it.category == ContinuityCategory.WEATHER_TIME && it.subjectName == "全局" && it.description.contains("暴雨深夜") }
        )
        assertTrue(
            "应抽取出林默换装候选",
            candidates.any { it.category == ContinuityCategory.COSTUME && it.subjectName == "林默" && it.description.contains("黑色风衣") }
        )
        assertTrue(
            "应抽取出林默持物候选",
            candidates.any { it.category == ContinuityCategory.PROP && it.subjectName == "林默" && it.description.contains("U盘") }
        )
        assertTrue(
            "应通过代词回指抽取出林默受伤候选",
            candidates.any { it.category == ContinuityCategory.INJURY_MAKEUP && it.subjectName == "林默" && it.description.contains("受伤流血") }
        )
        assertTrue(
            "应抽取出苏晚持物候选",
            candidates.any { it.category == ContinuityCategory.PROP && it.subjectName == "苏晚" && it.description.contains("黑伞") }
        )
        assertTrue(
            "应抽取出场景状态候选",
            candidates.any { it.category == ContinuityCategory.LOCATION_STATE && it.description.contains("起火燃烧") }
        )
    }

    @Test
    fun `extractRuleBasedCandidates ignores dialogue idioms fleeting actions and wrong pronouns`() {
        val (store, _) = newStore()
        val noisyChapter = """
            明明知道未来，握着鼠标的手却还是抖个不停。
            而且股票也不是一卖就能立刻把钱取出来，甚至周末都卖不了。
            然后双手握着开了盖的啤酒罐，深深叹了口气，咕咚咕咚灌了下去，接着就仰面躺在床上。
            李延珠看着屏幕没有说话。
            比起她瞒着的事情，这个事实反而更让我起了一身鸡皮疙瘩。
            一睁开眼，我立刻掏出手机查看日期。
            「我明明就只是拿着没动，才一天工夫就……」
            我明明就只是拿着没动，才一天工夫就……」
            抱着这样的想法，我凑过去想把手机从妹妹眼前拿开，可讽刺的是，妹妹看的并不是自己的账户。
            延珠根本不等我回答，直接掏出了手机。
        """.trimIndent()
        val candidates = store.extractRuleBasedCandidates(
            projectId = "proj_noise",
            episodeIndex = 1,
            chapterText = noisyChapter,
            characterNames = listOf("李延珠")
        )
        assertTrue("噪声正文不应抽取出任何连续性记录: $candidates", candidates.isEmpty())
    }

    @Test
    fun `clearAutoExtractedEntries removes auto entries and cleanup clamps legacy auto props`() {
        val (store, _) = newStore()
        val manual = ContinuityEntry("m1", "p", ContinuityCategory.PROP, "林默", "怀表", 1, null, origin = ContinuityOrigin.MANUAL)
        val autoProp = ContinuityEntry("a1", "p", ContinuityCategory.PROP, "全局", "旧自动道具", 1, null, origin = ContinuityOrigin.AUTO)
        val legacy = ContinuityEntry("l1", "p", ContinuityCategory.COSTUME, "林默", "旧礼服", 2, 5, origin = ContinuityOrigin.LEGACY)
        store.replaceAll("p", listOf(manual, autoProp, legacy))

        assertTrue(store.compactRedundantEntries("p") > 0)
        assertEquals(1, store.listEntries("p").first { it.id == "a1" }.endEpisodeIndex)
        assertNull(store.listEntries("p").first { it.id == "m1" }.endEpisodeIndex)
        assertTrue(store.resolveActiveForEpisode("p", 30).map { it.id } == listOf("m1"))

        assertEquals(1, store.clearAutoExtractedEntries("p"))
        assertEquals(listOf("m1", "l1"), store.listEntries("p").map { it.id })
        assertEquals(0, store.clearAutoExtractedEntries("p"))
    }

    @Test
    fun `automatic handoff and cleanup preserve distinct observations`() {
        val (store, _) = newStore()
        val ep1 = store.extractRuleBasedCandidates(
            projectId = "proj_clean",
            episodeIndex = 1,
            chapterText = "暴雨深夜。林默换上一件白色西装，又披上黑色风衣。",
            characterNames = listOf("林默")
        )
        // Single chapter should keep at most 1 costume entry for 林默
        assertEquals(1, ep1.count { it.category == ContinuityCategory.COSTUME && it.subjectName == "林默" })
        val added1 = store.upsertAutoExtractedEntries("proj_clean", 1, ep1)
        assertTrue(added1 > 0)
        // Repeat extraction on the same chapter is idempotent
        assertEquals(0, store.upsertAutoExtractedEntries("proj_clean", 1, ep1))

        val ep2 = store.extractRuleBasedCandidates(
            projectId = "proj_clean",
            episodeIndex = 2,
            chapterText = "清晨晴空。林默换上一身灰色长袍。",
            characterNames = listOf("林默")
        )
        store.upsertAutoExtractedEntries("proj_clean", 2, ep2)

        val episodes = (1..20).map { buildEpisode(projectId = "proj_clean", episodeNumber = it) }
        val warnings = store.detectContinuityWarnings("proj_clean", episodes)
        assertTrue("自动衔接后不应产生跨章冲突预警: $warnings", warnings.isEmpty())

        val weather = ContinuityEntry("rain", "weather", ContinuityCategory.WEATHER_TIME, "全局", "雨", 1,
            origin = ContinuityOrigin.AUTO)
        store.replaceAll("weather", listOf(weather, weather.copy(id = "duplicate"),
            weather.copy(id = "later", startEpisodeIndex = 5)))
        assertTrue(store.compactRedundantEntries("weather") > 0)
        assertEquals(listOf(1 to 1, 5 to 5), store.listEntries("weather").map { it.startEpisodeIndex to it.endEpisodeIndex })
        assertEquals(0, store.compactRedundantEntries("weather"))
    }

    @Test
    fun `every chapter completion order preserves returns to the same costume after reload and cleanup`() {
        val (store, dir) = newStore()
        for (order in listOf("245", "254", "425", "452", "524", "542")) {
            for (last in listOf("白西装", "黑风衣")) {
                val project = "order$order$last"
                val descriptions = mapOf(2 to "白西装", 4 to "蓝外套", 5 to last)
                for (digit in order) {
                    val ep = digit.digitToInt()
                    val item = ContinuityEntry("ep$ep", project, ContinuityCategory.COSTUME, "林默",
                        descriptions.getValue(ep), ep)
                    assertEquals(1, store.upsertAutoExtractedEntries(project, ep, listOf(item)))
                }
                val reloaded = ContinuityStateStore(dir)
                assertEquals(0, reloaded.compactRedundantEntries(project))
                assertEquals(listOf("白西装", "白西装", "蓝外套", last, last), (2..6).map { ep ->
                    reloaded.resolveActiveForEpisode(project, ep).single().description
                })
                assertTrue(reloaded.detectContinuityWarnings(project, emptyList()).isEmpty())
            }
        }
    }

    @Test
    fun `manual legacy and disabled rules survive extraction and cleanup`() {
        val (store, dir) = newStore()
        val manual = ContinuityEntry("manual", "p", ContinuityCategory.COSTUME, "林默", "婚服", 3, 6)
        store.upsertEntry(manual)
        val candidate = manual.copy(id = "auto", description = "风衣", endEpisodeIndex = null)
        for (ep in listOf(3, 4)) assertEquals(0, store.upsertAutoExtractedEntries("p", ep, listOf(candidate)))
        assertEquals(manual, ContinuityStateStore(dir).listEntries("p").single())
        store.importJson("old", """[{"id":"legacy","subjectName":"林默","category":"COSTUME","description":"旧礼服","startEpisodeIndex":3}]""")
        assertEquals(0, store.upsertAutoExtractedEntries("old", 4, listOf(candidate)))
        assertEquals(ContinuityOrigin.LEGACY, store.listEntries("old").single().origin)
        assertEquals(1, store.upsertAutoExtractedEntries("p", 7, listOf(candidate)))
        assertTrue(store.setEntryActive("p", "auto", false))
        assertEquals(0, store.upsertAutoExtractedEntries("p", 7, listOf(candidate.copy(id = "new"))))
        assertEquals(0, store.compactRedundantEntries("p"))
        assertTrue(ContinuityStateStore(dir).resolveActiveForEpisode("p", 7).isEmpty())
    }

    @Test
    fun `distinct imported observations at the same start both stop at the next chapter change`() {
        val (store, _) = newStore()
        val first = ContinuityEntry("a", "p", ContinuityCategory.COSTUME, "林默", "西装", 1,
            origin = ContinuityOrigin.AUTO)
        store.replaceAll("p", listOf(first, first.copy(id = "b", description = "风衣"),
            first.copy(id = "c", description = "衬衫", startEpisodeIndex = 4)))
        assertEquals(2, store.compactRedundantEntries("p"))
        assertEquals(setOf("西装", "风衣"), store.resolveActiveForEpisode("p", 3).map { it.description }.toSet())
        assertEquals("衬衫", store.resolveActiveForEpisode("p", 4).single().description)
        assertEquals(0, store.compactRedundantEntries("p"))
    }

    @Test
    fun `reenabling a costume reconciles chapters extracted while disabled`() {
        val (store, dir) = newStore()
        val middle = ContinuityEntry("middle", "p", ContinuityCategory.COSTUME, "林默", "婚服", 4)
        store.upsertAutoExtractedEntries("p", 4, listOf(middle))
        assertTrue(store.setEntryActive("p", middle.id, false))
        store.upsertAutoExtractedEntries("p", 6, listOf(middle.copy(id = "late", description = "黑风衣")))
        store.upsertAutoExtractedEntries("p", 2, listOf(middle.copy(id = "early", description = "白西装")))
        assertTrue(store.setEntryActive("p", middle.id, true))
        val reloaded = ContinuityStateStore(dir)
        assertEquals(listOf("白西装", "婚服", "婚服", "黑风衣"), (3..6).map { ep ->
            reloaded.resolveActiveForEpisode("p", ep).single().description
        })
        assertEquals(0, reloaded.compactRedundantEntries("p"))
    }

    @Test
    fun `multiple props coexist in prompts and distinct manual states survive cleanup`() {
        val (store, _) = newStore()
        val watch = ContinuityEntry("watch", "props", ContinuityCategory.PROP, "林默", "手表", 1, 4)
        val bag = watch.copy(id = "bag", description = "背包")
        store.replaceAll("props", listOf(watch, bag))
        assertEquals(0, store.compactRedundantEntries("props"))
        val prompt = store.formatPromptDirectives(store.resolveActiveForEpisode("props", 2))
        assertTrue("手表" in prompt && "背包" in prompt)
        assertTrue(store.detectContinuityWarnings("props", emptyList()).isEmpty())
        val old = watch.copy(category = ContinuityCategory.COSTUME, description = "衬衫")
        store.replaceAll("props", listOf(old, old.copy(id = "second", description = "风衣")))
        assertEquals(0, store.compactRedundantEntries("props"))
        assertEquals(2, store.listEntries("props").size)
        assertTrue(store.detectContinuityWarnings("props", emptyList()).isNotEmpty())
    }

    @Test
    fun `exportJson and importJson support round trip raw array and cross project migration`() {
        val (store, _) = newStore()
        val original = listOf(
            ContinuityEntry(
                id = "exp_1",
                projectId = "proj_a",
                category = ContinuityCategory.COSTUME,
                subjectName = "林默",
                description = "黑色西装",
                startEpisodeIndex = 1,
                endEpisodeIndex = 2,
                isActive = true,
                updatedAtMs = 1111L
            ),
            ContinuityEntry(
                id = "exp_2",
                projectId = "proj_a",
                category = ContinuityCategory.WEATHER_TIME,
                subjectName = "全局",
                description = "大雪纷飞",
                startEpisodeIndex = 3,
                endEpisodeIndex = null,
                isActive = false,
                updatedAtMs = 2222L
            )
        )
        store.replaceAll("proj_a", original)

        val exported = store.exportJson("proj_a")
        assertTrue(exported.contains("黑色西装"))
        assertTrue(exported.contains("WEATHER_TIME"))

        // Import into another project normalizes projectId and preserves all fields
        val imported = store.importJson("proj_b", exported)
        assertEquals(2, imported.size)
        assertTrue(imported.all { it.projectId == "proj_b" })
        assertEquals(2, imported.first { it.id == "exp_1" }.endEpisodeIndex)
        assertNull(imported.first { it.id == "exp_2" }.endEpisodeIndex)
        assertFalse(imported.first { it.id == "exp_2" }.isActive)

        // Malformed JSON should not corrupt existing project data
        val badImport = store.importJson("proj_b", "not-valid-json")
        assertTrue(badImport.isEmpty())
        assertEquals(2, store.listEntries("proj_b").size)

        // Raw JSON array format is also supported
        val rawArrayJson = """
            [
              {
                "id": "raw_1",
                "category": "PROP",
                "subjectName": "苏晚",
                "description": "红色信封",
                "startEpisodeIndex": 1,
                "isActive": true
              }
            ]
        """.trimIndent()
        val rawImported = store.importJson("proj_c", rawArrayJson)
        assertEquals(1, rawImported.size)
        assertEquals("proj_c", rawImported.single().projectId)
        assertEquals(ContinuityCategory.PROP, rawImported.single().category)
        assertEquals("红色信封", rawImported.single().description)
    }

    @Test
    fun `context constructor stores ledger under app filesDir`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ContinuityStateStore(context)
        val saved = store.upsertEntry(
            ContinuityEntry(
                id = "ctx_1",
                projectId = "proj_ctx",
                category = ContinuityCategory.LOCATION_STATE,
                subjectName = "旧书店",
                description = "木门上贴有封条",
                startEpisodeIndex = 1
            )
        )
        assertEquals(1, saved.size)
        val expected = File(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR), "continuity_proj_ctx.json")
        assertTrue(expected.isFile)
        store.deleteEntry("proj_ctx", "ctx_1")
    }

    @Test
    fun `legacy root continuity file migrates once into canonical subdir and delete cleans legacy file`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val projectId = "proj_legacy_mig"
        val legacyRootFile = File(context.filesDir, "continuity_${projectId}.json")
        val canonicalFile = File(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR), "continuity_${projectId}.json")
        canonicalFile.delete()
        legacyRootFile.writeText(
            """
            [
              {
                "id": "leg_1",
                "projectId": "$projectId",
                "category": "PROP",
                "subjectName": "林渊",
                "description": "怀中藏着半块玉佩",
                "startEpisodeIndex": 1,
                "isActive": true
              }
            ]
            """.trimIndent()
        )

        val store = ContinuityStateStore(context)
        assertEquals("leg_1", store.entriesForArchive(projectId).single().id)
        assertTrue(legacyRootFile.exists())
        val loaded = store.listEntries(projectId)
        assertEquals(1, loaded.size)
        assertEquals("leg_1", loaded.single().id)
        assertTrue(canonicalFile.isFile)
        assertFalse(legacyRootFile.exists())

        // Recreate a stale legacy root file and verify deleteEntry cleans it up so entry never resurrects
        legacyRootFile.writeText(canonicalFile.readText())
        store.deleteEntry(projectId, "leg_1")
        assertFalse(legacyRootFile.exists())
        assertTrue(store.listEntries(projectId).isEmpty())
    }
}
