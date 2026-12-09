package com.huangguo.drama.domain

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NovelChapterParserAndMigrationTest {

    private lateinit var context: Context
    private lateinit var testRootDir: File
    private val createdDbNames = mutableListOf<String>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        testRootDir = File(context.cacheDir, "novel_parser_mig_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        createdDbNames.forEach { context.deleteDatabase(it) }
        createdDbNames.clear()
        testRootDir.deleteRecursively()
    }

    private fun newDbName(prefix: String): String {
        val name = "${prefix}_${UUID.randomUUID().toString().take(8)}.db"
        context.deleteDatabase(name)
        createdDbNames.add(name)
        return name
    }

    private fun tableColumns(database: DramaDatabase, tableName: String): Set<String> {
        val columns = mutableSetOf<String>()
        database.openHelper.readableDatabase.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) {
                    columns.add(cursor.getString(nameIdx))
                }
            }
        }
        return columns
    }

    private fun buildRepository(database: DramaDatabase): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val synthesizer = LocalDramaVideoSynthesizer()
        val registry = VideoModelAdapterRegistry(listOf(LocalDemoVideoAdapter(synthesizer, shotsDir)))
        val configStore = SecureConfigStore(context)
        val coordinator = VideoGenerationCoordinator(
            dao = database.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        return DramaRepository(
            dao = database.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            coordinator = coordinator,
            scriptGenerator = LlmScriptGenerator(httpSupport),
            synthesizer = synthesizer,
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            keyframesDir = keyframesDir,
            audioDir = audioDir
        )
    }

    // -------------------------------------------------------------------------
    // 1. UTF-8 & GB18030 TXT Multi-Chapter Parsing
    // -------------------------------------------------------------------------

    @Test
    fun `parseFile decodes UTF-8 multi-chapter novel with mixed Chinese and English headings losslessly`() {
        val rawNovel = """
            《暗夜执剑人》
            作者：苍岚

            第1章 雨夜重逢
            暴雨倾盆，青石板泛着冷光。
            林渊撑伞站在长街尽头，目光落在那盏熄灭的灯笼上。

            第一百二十三章 暗流涌动
            城主府内灯火通明，宾客推杯换盏。
            无人察觉，屋檐之上早已伏着三道黑影。

            卷二 第1回 破局之时
            “此局已成，诸君请入瓮。”
            话音未落，铁门轰然闭合。

            Chapter 4: Dawn Over the Iron Gate
            Morning mist drifted across the courtyard.
            He sheathed the blade without looking back.
        """.trimIndent()

        val utf8File = File(testRootDir, "暗夜执剑人.txt")
        // Write with UTF-8 BOM to also verify BOM stripping
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        utf8File.writeBytes(bom + rawNovel.toByteArray(Charsets.UTF_8))

        val parsed = NovelChapterParser.parseFile(utf8File)
        assertEquals("暗夜执剑人", parsed.bookTitle)
        assertEquals(4, parsed.chapters.size)

        assertEquals(1, parsed.chapters[0].chapterNumber)
        assertEquals("第1章 雨夜重逢", parsed.chapters[0].title)
        assertTrue(parsed.chapters[0].content.contains("暴雨倾盆，青石板泛着冷光。"))
        assertTrue(parsed.chapters[0].content.contains("林渊撑伞站在长街尽头，目光落在那盏熄灭的灯笼上。"))

        assertEquals(2, parsed.chapters[1].chapterNumber)
        assertEquals("第一百二十三章 暗流涌动", parsed.chapters[1].title)
        assertTrue(parsed.chapters[1].content.contains("无人察觉，屋檐之上早已伏着三道黑影。"))

        assertEquals(3, parsed.chapters[2].chapterNumber)
        assertEquals("卷二 第1回 破局之时", parsed.chapters[2].title)
        assertTrue(parsed.chapters[2].content.contains("话音未落，铁门轰然闭合。"))

        assertEquals(4, parsed.chapters[3].chapterNumber)
        assertEquals("Chapter 4: Dawn Over the Iron Gate", parsed.chapters[3].title)
        assertTrue(parsed.chapters[3].content.contains("He sheathed the blade without looking back."))

        assertEquals(parsed.chapters.sumOf { it.wordCount }, parsed.totalWordCount)
        assertTrue(parsed.totalWordCount > 0)
    }

    @Test
    fun `parseFile auto-detects GB18030 encoded TXT novel without mojibake`() {
        val gbText = """
            第一章 沧海初见
            长风卷起细雪，客栈门扉吱呀作响。
            掌柜抬头望去，只见来人腰悬古剑，眉目如画。

            第二章 雪夜密谈
            炉火微弱，茶烟袅袅。
            “这封密信，天亮前必须送到京城。”
        """.trimIndent()

        val gbFile = File(testRootDir, "沧海剑歌_gbk.txt")
        gbFile.writeBytes(gbText.toByteArray(Charset.forName("GB18030")))

        val parsed = NovelChapterParser.parseFile(gbFile)
        assertEquals("沧海剑歌_gbk", parsed.bookTitle)
        assertEquals(2, parsed.chapters.size)
        assertEquals("第一章 沧海初见", parsed.chapters[0].title)
        assertTrue(parsed.chapters[0].content.contains("长风卷起细雪，客栈门扉吱呀作响。"))
        assertEquals("第二章 雪夜密谈", parsed.chapters[1].title)
        assertTrue(parsed.chapters[1].content.contains("这封密信，天亮前必须送到京城。"))
        assertEquals(parsed.chapters.sumOf { it.wordCount }, parsed.totalWordCount)
    }

    // -------------------------------------------------------------------------
    // 2. Untitled Long Text Auto-Splitting (~3,000 chars at Paragraph Boundaries)
    // -------------------------------------------------------------------------

    @Test
    fun `parseRawText auto-splits untitled long text near 3000 chars along natural paragraph boundaries`() {
        // 30 paragraphs x ~250 Chinese chars = ~7,500 chars -> should split into ~3 chapters
        val baseSentence = "夜色沉沉，雨滴敲打着斑驳的青瓦，远处的钟楼传来低沉的回响，街道上空无一人，只有路灯投下长长的影子。" // 50 chars
        val paragraphs = (1..30).map { idx ->
            "段落${idx.toString().padStart(2, '0')}：" + baseSentence.repeat(5)
        }
        val rawLongText = paragraphs.joinToString("\n")

        val parsed = NovelChapterParser.parseRawText(rawLongText, fallbackTitle = "无标题长篇测试")
        assertEquals("无标题长篇测试", parsed.bookTitle)
        assertTrue("Expected at least 3 auto-split chapters, got ${parsed.chapters.size}", parsed.chapters.size >= 3)

        // Verify chapter numbering and size bounds
        parsed.chapters.forEachIndexed { idx, ch ->
            assertEquals(idx + 1, ch.chapterNumber)
            assertEquals("第${idx + 1}章", ch.title)
            assertTrue(ch.wordCount in 1..3_200)
        }

        // Verify zero paragraph loss across all split chapters
        val rejoinedParagraphs = parsed.chapters
            .flatMap { it.content.split('\n') }
            .filter { it.isNotBlank() }
        assertEquals(paragraphs, rejoinedParagraphs)
        assertEquals(parsed.chapters.sumOf { it.wordCount }, parsed.totalWordCount)
    }

    // -------------------------------------------------------------------------
    // 3. Minimal Real EPUB ZIP Parsing & Zip Slip Protection
    // -------------------------------------------------------------------------

    @Test
    fun `parseFile parses minimal real EPUB following spine order strips scripts styles decodes entities and blocks Zip Slip`() {
        val epubFile = File(testRootDir, "sample_novel.epub")
        ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
            fun addEntry(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            addEntry("mimetype", "application/epub+zip")
            addEntry(
                "META-INF/container.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent()
            )
            addEntry(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>星海长歌</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="evil" href="../../../etc/passwd" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="evil"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """.trimIndent()
            )
            addEntry(
                "OEBPS/text/ch1.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head>
                    <title>第一章 启航</title>
                    <style>body { color: #fff; font-size: 14px; }</style>
                    <script>alert('xss');</script>
                  </head>
                  <body>
                    <h1>第一章 启航</h1>
                    <p>飞船穿过尘埃带，舰桥屏幕上闪烁着&quot;A &amp; B&quot;&nbsp;&lt;警告&gt;。</p>
                    <p>舰长沉声下令：全速前进。</p>
                  </body>
                </html>
                """.trimIndent()
            )
            addEntry(
                "OEBPS/text/ch2.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>第二章 跃迁</title></head>
                  <body>
                    <h2>第二章 跃迁</h2>
                    <p>星光拉成长线，舷窗外一片寂静。<br/>三秒后，跃迁引擎轰鸣启动。</p>
                  </body>
                </html>
                """.trimIndent()
            )
        }

        // Verify Zip Slip helper directly
        assertNull(NovelChapterParser.normalizeSafeZipPath("../../etc/passwd"))
        assertNull(NovelChapterParser.normalizeSafeZipPath("/etc/passwd"))
        assertEquals("OEBPS/text/ch1.xhtml", NovelChapterParser.normalizeSafeZipPath("OEBPS/text/./ch1.xhtml"))

        val parsed = NovelChapterParser.parseFile(epubFile)
        assertEquals("星海长歌", parsed.bookTitle)
        assertEquals(2, parsed.chapters.size)

        // Spine order must be ch1 then ch2 (evil Zip Slip entry safely skipped)
        assertEquals(1, parsed.chapters[0].chapterNumber)
        assertEquals("第一章 启航", parsed.chapters[0].title)
        assertFalse(parsed.chapters[0].content.contains("alert("))
        assertFalse(parsed.chapters[0].content.contains("font-size"))
        assertTrue(parsed.chapters[0].content.contains(""""A & B" <警告>"""))
        assertTrue(parsed.chapters[0].content.contains("舰长沉声下令：全速前进。"))

        assertEquals(2, parsed.chapters[1].chapterNumber)
        assertEquals("第二章 跃迁", parsed.chapters[1].title)
        assertTrue(parsed.chapters[1].content.contains("星光拉成长线，舷窗外一片寂静。"))
        assertTrue(parsed.chapters[1].content.contains("三秒后，跃迁引擎轰鸣启动。"))
        assertEquals(parsed.chapters.sumOf { it.wordCount }, parsed.totalWordCount)
    }

    // -------------------------------------------------------------------------
    // 4. Room MIGRATION_4_5 Real SQLite Migration & Repository Integration
    // -------------------------------------------------------------------------

    @Test
    fun `real sqlite v4 migrates to v5 preserving all existing rows and applying Phase 1 defaults`() = runTest {
        assertEquals(4, DramaDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, DramaDatabase.MIGRATION_4_5.endVersion)

        val dbName = newDbName("mig_v4_to_v5")
        val v4Helper = object : SQLiteOpenHelper(context, dbName, null, 4) {
            override fun onCreate(sqLiteDb: SQLiteDatabase) {
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `drama_projects` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `genreName` TEXT NOT NULL, `logline` TEXT NOT NULL, `visualStyle` TEXT NOT NULL, `aspectRatio` TEXT NOT NULL, `defaultProviderId` TEXT NOT NULL, `coverColorStart` INTEGER NOT NULL, `coverColorEnd` INTEGER NOT NULL, `isPublishedToTheater` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `character_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `roleTag` TEXT NOT NULL, `appearancePrompt` TEXT NOT NULL, `wardrobePrompt` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `voiceStyle` TEXT NOT NULL, `accentColor` INTEGER NOT NULL, `voiceId` TEXT NOT NULL DEFAULT 'zh_male_calm', `voiceReferencePath` TEXT NOT NULL DEFAULT '', `voiceReferenceUrl` TEXT NOT NULL DEFAULT '', `outfitState` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `scene_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `environmentPrompt` TEXT NOT NULL, `lightingStyle` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `localImagePath` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `shot_takes` (`id` TEXT NOT NULL, `shotId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `remoteVideoUrl` TEXT NOT NULL, `localVideoPath` TEXT NOT NULL, `isSelected` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `note` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episodes` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT NOT NULL, `synopsis` TEXT NOT NULL, `hookEnding` TEXT NOT NULL, `exportedVideoPath` TEXT NOT NULL, `exportedAt` INTEGER NOT NULL, `bgmStyle` TEXT NOT NULL DEFAULT '悬疑燃向', `burnSubtitles` INTEGER NOT NULL DEFAULT 1, `storyMemorySummary` TEXT NOT NULL DEFAULT '', `subtitleStyleId` TEXT NOT NULL DEFAULT 'hongguo_gold', PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `storyboard_shots` (`id` TEXT NOT NULL, `episodeId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `shotIndex` INTEGER NOT NULL, `scaleName` TEXT NOT NULL, `cameraMovementName` TEXT NOT NULL, `characterIdsJson` TEXT NOT NULL, `visualPrompt` TEXT NOT NULL, `dialogue` TEXT NOT NULL, `emotionMood` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `firstFrameUrl` TEXT NOT NULL, `lastFrameUrl` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `statusName` TEXT NOT NULL, `progressPercent` INTEGER NOT NULL, `remoteTaskId` TEXT NOT NULL, `remoteVideoUrl` TEXT NOT NULL, `localVideoPath` TEXT NOT NULL, `errorMessage` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `sceneId` TEXT NOT NULL DEFAULT '', `keyframeLocalPath` TEXT NOT NULL DEFAULT '', `localAudioPath` TEXT NOT NULL DEFAULT '', `audioDurationMs` INTEGER NOT NULL DEFAULT 0, `lipSyncedVideoPath` TEXT NOT NULL DEFAULT '', `remotePollEndpoint` TEXT NOT NULL DEFAULT '', `sfxCue` TEXT NOT NULL DEFAULT '', `transitionType` TEXT NOT NULL DEFAULT 'cut', `trimStartMs` INTEGER NOT NULL DEFAULT 0, `trimEndMs` INTEGER NOT NULL DEFAULT 0, `audioOffsetMs` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `theater_dramas` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, `genreName` TEXT NOT NULL, `totalEpisodes` INTEGER NOT NULL, `updatedEpisodes` INTEGER NOT NULL, `rating` REAL NOT NULL, `hotScoreLabel` TEXT NOT NULL, `modelBadge` TEXT NOT NULL, `rankNumber` INTEGER, `isFollowed` INTEGER NOT NULL, `isUserCreated` INTEGER NOT NULL, `sourceProjectId` TEXT, `coverPaletteStart` INTEGER NOT NULL, `coverPaletteEnd` INTEGER NOT NULL, `tagsJson` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `theater_episodes` (`id` TEXT NOT NULL, `dramaId` TEXT NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT NOT NULL, `synopsis` TEXT NOT NULL, `videoUri` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `likesCount` INTEGER NOT NULL, `isLiked` INTEGER NOT NULL, `modelLabel` TEXT NOT NULL, `danmakuJson` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `task_logs` (`id` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `providerName` TEXT NOT NULL, `shotId` TEXT NOT NULL, `action` TEXT NOT NULL, `httpCode` INTEGER NOT NULL, `success` INTEGER NOT NULL, `message` TEXT NOT NULL, `rawSnippet` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_history` (`dramaId` TEXT NOT NULL, `lastEpisodeNumber` INTEGER NOT NULL, `watchedAt` INTEGER NOT NULL, PRIMARY KEY(`dramaId`))"
                )

                sqLiteDb.execSQL(
                    "INSERT INTO drama_projects VALUES ('p_v4','长篇老项目','ANCIENT_MYSTERY','旧梗概','写实电影','16:9','local_demo',11,22,0,4000)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO episodes VALUES ('e_v4','p_v4',1,'第1集 旧章','旧简介','旧悬念','/tmp/v4.mp4',4100,'古风悬疑',1,'前情v4','ancient_amber')"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO storyboard_shots VALUES ('s_v4','e_v4','p_v4',1,'MS','PUSH_IN','[]','雨夜古街','台词v4','悬疑',5,'','','local_demo','','COMPLETED',100,'','','/tmp/s4.mp4','',4200,'','','',0,'','','rain','fade',100,4800,-50)"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v4Helper.writableDatabase.close()
        v4Helper.close()

        val migrated = Room.databaseBuilder(context, DramaDatabase::class.java, dbName)
            .addMigrations(
                DramaDatabase.MIGRATION_1_2,
                DramaDatabase.MIGRATION_2_3,
                DramaDatabase.MIGRATION_3_4,
                DramaDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migrated.dramaDao()

            // Verify new columns exist
            assertTrue(tableColumns(migrated, "drama_projects").containsAll(listOf("narratorVoiceId", "storyBibleNotes")))
            assertTrue(tableColumns(migrated, "episodes").contains("sourceNovelText"))
            assertTrue(tableColumns(migrated, "storyboard_shots").contains("narration"))

            // Verify existing v4 data preserved & new defaults applied
            val proj = dao.getProject("p_v4")?.toDomain()
            assertNotNull(proj)
            assertEquals("长篇老项目", proj?.title)
            assertEquals("16:9", proj?.aspectRatio)
            assertEquals("zh_male_calm", proj?.narratorVoiceId)
            assertEquals("", proj?.storyBibleNotes)

            val ep = dao.getEpisode("e_v4")?.toDomain()
            assertNotNull(ep)
            assertEquals("第1集 旧章", ep?.title)
            assertEquals("ancient_amber", ep?.subtitleStyleId)
            assertEquals("", ep?.sourceNovelText)

            val shot = dao.getShot("s_v4")?.toDomain()
            assertNotNull(shot)
            assertEquals("台词v4", shot?.dialogue)
            assertEquals(100L, shot?.trimStartMs)
            assertEquals(4800L, shot?.trimEndMs)
            assertEquals(-50L, shot?.audioOffsetMs)
            assertEquals("", shot?.narration)

            // Verify writing & reading new v5 fields
            dao.upsertShot(shot!!.copy(narration = "旁白：那一夜，长安城的雨下个不停。").toEntity())
            assertEquals("旁白：那一夜，长安城的雨下个不停。", dao.getShot("s_v4")?.narration)

            // Verify Repository extensions against migrated v5 DB
            val repo = buildRepository(migrated)
            repo.updateProjectProductionSettings(
                projectId = "p_v4",
                aspectRatio = VideoAspectRatio.CINEMA_21_9.ratio,
                narratorVoiceId = "zh_female_narrator",
                storyBibleNotes = "世界观：大唐暗影司；主角不可提前暴露身份。"
            )
            val updatedProj = dao.getProject("p_v4")?.toDomain()!!
            assertEquals("21:9", updatedProj.aspectRatio)
            assertEquals("zh_female_narrator", updatedProj.narratorVoiceId)
            assertEquals("世界观：大唐暗影司；主角不可提前暴露身份。", updatedProj.storyBibleNotes)
            assertTrue(updatedProj.updatedAt >= 4000L)

            val novelFile = File(testRootDir, "长篇导入测试.txt").apply {
                writeText(
                    """
                    第1章 长安夜雨
                    ${"暴雨冲刷着朱雀大街的石板路，远方灯火明灭不定。".repeat(8)}

                    第2章 暗影浮现
                    ${"黑衣人悄然跃上屋脊，手中长剑寒光凛冽，在暴雨中划出一道冷峻弧光，直指城楼之上的巡夜禁军。".repeat(3)}
                    """.trimIndent(),
                    Charsets.UTF_8
                )
            }
            val importRes = repo.importNovelFile("p_v4", novelFile)
            assertTrue("Expected importNovelFile success: ${importRes.exceptionOrNull()}", importRes.isSuccess)
            val importedBook = importRes.getOrThrow()
            assertEquals(2, importedBook.chapters.size)

            val allEpisodes = dao.getProjectEpisodes("p_v4").map { it.toDomain() }
            // 1 existing v4 episode + 2 newly imported chapters
            assertEquals(3, allEpisodes.size)
            assertEquals(2, allEpisodes[1].episodeNumber)
            assertEquals("第1章 长安夜雨", allEpisodes[1].title)
            assertTrue(allEpisodes[1].synopsis.length <= 120)
            assertTrue(allEpisodes[1].sourceNovelText.length > 120)
            assertEquals(3, allEpisodes[2].episodeNumber)
            assertEquals("第2章 暗影浮现", allEpisodes[2].title)
            assertTrue(allEpisodes[2].sourceNovelText.contains("黑衣人悄然跃上屋脊"))
        } finally {
            migrated.close()
        }
    }
}
