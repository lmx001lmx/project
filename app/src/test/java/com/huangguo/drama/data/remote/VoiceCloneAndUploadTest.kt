package com.huangguo.drama.data.remote

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Base64
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
class VoiceCloneAndUploadTest {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
        tempDir = createTempDirectory("voice_clone_upload_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `imageHostUploader litterbox free uploads without apiKey and returns plain text url`() = runTest {
        val sampleFile = File(tempDir, "hero_ref.wav").apply {
            writeBytes("RIFF-FAKE-WAV-PAYLOAD".toByteArray(Charsets.UTF_8))
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/plain")
                .setBody("https://litter.catbox.moe/abc123.wav\n")
        )

        val uploader = ImageHostUploader(httpClient)
        val config = ImageHostConfig(
            uploadUrl = server.url("/resources/internals/api.php").toString(),
            apiKey = "",
            mode = ImageHostMode.LITTERBOX_FREE
        )

        val uploadedUrl = uploader.uploadFile(config, sampleFile, "audio/wav")

        assertEquals("https://litter.catbox.moe/abc123.wav", uploadedUrl)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/resources/internals/api.php", recorded.path)
        assertNull(recorded.getHeader("Authorization"))
        val bodyText = recorded.body.readUtf8()
        assertTrue(bodyText.contains("name=\"reqtype\""))
        assertTrue(bodyText.contains("fileupload"))
        assertTrue(bodyText.contains("name=\"time\""))
        assertTrue(bodyText.contains("24h"))
        assertTrue(bodyText.contains("name=\"fileToUpload\""))
        assertTrue(bodyText.contains("filename=\"hero_ref.wav\""))
        assertTrue(bodyText.contains("RIFF-FAKE-WAV-PAYLOAD"))
    }

    @Test
    fun `imageHostUploader litterbox free throws AdapterException on invalid non-http response`() = runTest {
        val sampleFile = File(tempDir, "bad_ref.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("ERROR: upload rejected")
        )

        val uploader = ImageHostUploader(httpClient)
        val config = ImageHostConfig(
            uploadUrl = server.url("/api.php").toString(),
            mode = ImageHostMode.LITTERBOX_FREE
        )

        try {
            uploader.uploadFile(config, sampleFile, "image/png")
            fail("Expected AdapterException for non-http Litterbox response")
        } catch (e: AdapterException) {
            assertEquals(200, e.httpCode)
            assertTrue(e.rawBody.contains("ERROR: upload rejected"))
        }
    }

    @Test
    fun `imageHostUploader presigned put uploads raw bytes and strips query string`() = runTest {
        val payloadBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val imageFile = File(tempDir, "keyframe_01.png").apply {
            writeBytes(payloadBytes)
        }
        server.enqueue(MockResponse().setResponseCode(200))

        val presignedUrl = server.url(
            "/drama-bucket/keyframes/keyframe_01.png?X-Amz-Signature=deadbeef&Expires=1893456000"
        ).toString()
        val uploader = ImageHostUploader(httpClient)
        val config = ImageHostConfig(
            uploadUrl = presignedUrl,
            mode = ImageHostMode.PRESIGNED_PUT
        )

        val publicUrl = uploader.uploadFile(config, imageFile, "image/png")

        assertEquals(presignedUrl.substringBefore("?"), publicUrl)
        assertFalse(publicUrl.contains("?"))

        val recorded = server.takeRequest()
        assertEquals("PUT", recorded.method)
        assertTrue(recorded.getHeader("Content-Type").orEmpty().startsWith("image/png"))
        assertArrayEquals(payloadBytes, recorded.body.readByteArray())
    }

    @Test
    fun `imageHostUploader presigned put uses publicUrlOverride and optional auth header`() = runTest {
        val payloadBytes = "AUDIO-RAW-DATA".toByteArray(Charsets.UTF_8)
        val audioFile = File(tempDir, "voice_sample.mp3").apply {
            writeBytes(payloadBytes)
        }
        server.enqueue(MockResponse().setResponseCode(201))

        val presignedUrl = server.url("/cos-upload/voice_sample.mp3?sign=xyz").toString()
        val uploader = ImageHostUploader(httpClient)
        val config = ImageHostConfig(
            uploadUrl = presignedUrl,
            apiKey = "oss-temp-token",
            authHeaderName = "Authorization",
            authValuePrefix = "Bearer ",
            mode = ImageHostMode.PRESIGNED_PUT,
            publicUrlOverride = "https://cdn.huangguo.tv/voices/voice_sample.mp3"
        )

        val publicUrl = uploader.uploadFile(config, audioFile, "audio/mpeg")

        assertEquals("https://cdn.huangguo.tv/voices/voice_sample.mp3", publicUrl)

        val recorded = server.takeRequest()
        assertEquals("PUT", recorded.method)
        assertEquals("Bearer oss-temp-token", recorded.getHeader("Authorization"))
        assertTrue(recorded.getHeader("Content-Type").orEmpty().startsWith("audio/mpeg"))
        assertArrayEquals(payloadBytes, recorded.body.readByteArray())
    }

    @Test
    fun `cloudTts fish speech injects base64 references array from local reference audio`() = runTest {
        val refBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00, 0x57, 0x41, 0x56, 0x45)
        val refAudioFile = File(tempDir, "char_voice_ref.wav").apply {
            writeBytes(refBytes)
        }
        val expectedBase64 = Base64.getEncoder().encodeToString(refBytes)

        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02, 0x03)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3))
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.FISH_SPEECH,
            baseUrl = server.url("").toString(),
            apiKey = "fish-key-clone"
        )

        val result = service.synthesizeDialogue(
            config = config,
            text = "今晚这场戏，由我来收尾。",
            voiceId = "hero_voice_id",
            outputBaseName = "fish_clone_shot",
            referenceAudioPath = refAudioFile.absolutePath
        )

        assertTrue(result.usedRemote)
        assertArrayEquals(fakeMp3, result.audioFile.readBytes())

        val recorded = server.takeRequest()
        assertEquals("/v1/tts", recorded.path)
        val reqJson = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val references = reqJson["references"]?.jsonArray
        assertTrue(references != null && references.size == 1)
        val firstRef = references!![0].jsonObject
        assertEquals(expectedBase64, firstRef["audio"]?.jsonPrimitive?.content)
        assertEquals("", firstRef["text"]?.jsonPrimitive?.content)
    }

    @Test
    fun `cloudTts dashscope cosyvoice injects reference_audio_url into parameters`() = runTest {
        val fakeMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 0x55, 0x66)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3))
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
            baseUrl = server.url("/api/v1").toString(),
            apiKey = "dash-key-clone"
        )
        val refUrl = "https://cdn.example.com/voices/lu_chenzhou_5s.wav"

        val result = service.synthesizeDialogue(
            config = config,
            text = "你以为我真的输了吗？",
            voiceId = "longxiaochun",
            outputBaseName = "cosyvoice_clone_shot",
            emotion = "angry",
            referenceAudioUrl = refUrl
        )

        assertTrue(result.usedRemote)
        assertArrayEquals(fakeMp3, result.audioFile.readBytes())

        val recorded = server.takeRequest()
        val reqJson = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val parameters = reqJson["parameters"]?.jsonObject
        assertEquals(refUrl, parameters?.get("reference_audio_url")?.jsonPrimitive?.content)
    }

    @Test
    fun `cloudTts minimax tts injects reference_audio_url into voice_setting`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "base_resp": { "status_code": 0, "status_msg": "success" },
                      "data": { "audio": "4944330300010203" }
                    }
                    """.trimIndent()
                )
        )

        val service = CloudTtsService(httpClient, tempDir)
        val config = TtsModelConfig(
            providerType = TtsProviderType.MINIMAX_TTS,
            baseUrl = server.url("/v1").toString(),
            apiKey = "minimax-key-clone"
        )
        val refUrl = "https://cdn.example.com/voices/su_wanqing_8s.mp3"

        val result = service.synthesizeDialogue(
            config = config,
            text = "一切才刚刚开始。",
            voiceId = "female-shaonv",
            outputBaseName = "minimax_clone_shot",
            emotion = "surprised",
            referenceAudioUrl = refUrl
        )

        assertTrue(result.usedRemote)
        assertArrayEquals(
            byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02, 0x03),
            result.audioFile.readBytes()
        )

        val recorded = server.takeRequest()
        val reqJson = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val voiceSetting = reqJson["voice_setting"]?.jsonObject
        assertEquals(refUrl, voiceSetting?.get("reference_audio_url")?.jsonPrimitive?.content)
    }

    @Test
    fun `promptCompiler injects character outfitState into video and keyframe prompts`() {
        val project = DramaProject(
            id = "proj_outfit",
            title = "暗夜契约",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "受伤归来的男主在宴会厅逆袭"
        )
        val injuredHero = CharacterAsset(
            id = "char_hero",
            projectId = "proj_outfit",
            name = "陆沉舟",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，短黑碎发",
            wardrobePrompt = "黑色高定双排扣西装",
            outfitState = "黑色高定西装·左臂缠绷带"
        )
        val normalHeroine = CharacterAsset(
            id = "char_heroine",
            projectId = "proj_outfit",
            name = "苏晚晴",
            roleTag = "女主",
            appearancePrompt = "清冷眉眼",
            wardrobePrompt = "酒红丝绒长裙",
            outfitState = ""
        )
        val shot = StoryboardShot(
            id = "shot_outfit",
            episodeId = "ep_2",
            projectId = "proj_outfit",
            shotIndex = 1,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf("char_hero"),
            visualPrompt = "男主单手推开宴会厅大门，目光冷峻",
            dialogue = "游戏结束了。"
        )

        val seedancePrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = project,
            shot = shot,
            characters = listOf(injuredHero, normalHeroine)
        )
        val runwayPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = project,
            shot = shot,
            characters = listOf(injuredHero, normalHeroine)
        )
        val keyframePrompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(injuredHero, normalHeroine)
        )

        val expectedInjection = "当前着装/连续性状态：黑色高定西装·左臂缠绷带"
        assertTrue(seedancePrompt.contains(expectedInjection))
        assertTrue(runwayPrompt.contains("current outfit state: 黑色高定西装·左臂缠绷带"))
        assertTrue(keyframePrompt.contains(expectedInjection))

        val heroineShot = shot.copy(characterIds = listOf("char_heroine"))
        val heroinePrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = project,
            shot = heroineShot,
            characters = listOf(injuredHero, normalHeroine)
        )
        assertFalse(heroinePrompt.contains("当前着装/连续性状态："))
    }

    @Test
    fun `dramaDatabase migration 2 to 3 and entity round trip preserve all new fields`() = runTest {
        assertEquals(2, DramaDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, DramaDatabase.MIGRATION_2_3.endVersion)

        val character = CharacterAsset(
            id = "char_v3",
            projectId = "proj_v3",
            name = "陆沉舟",
            roleTag = "男主",
            appearancePrompt = "冷峻轮廓",
            wardrobePrompt = "黑色风衣",
            voiceReferencePath = "/storage/emulated/0/ref/hero.wav",
            voiceReferenceUrl = "https://cdn.example.com/ref/hero.wav",
            outfitState = "黑色高定西装·左臂缠绷带"
        )
        assertEquals(character, character.toEntity().toDomain())

        val shot = StoryboardShot(
            id = "shot_v3",
            episodeId = "ep_v3",
            projectId = "proj_v3",
            shotIndex = 2,
            visualPrompt = "反手一记耳光",
            dialogue = "住口！",
            sfxCue = "slap",
            transitionType = "flash_white"
        )
        assertEquals(shot, shot.toEntity().toDomain())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE `character_assets` (
                            `id` TEXT NOT NULL,
                            `projectId` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `roleTag` TEXT NOT NULL,
                            `appearancePrompt` TEXT NOT NULL,
                            `wardrobePrompt` TEXT NOT NULL,
                            `referenceImageUrl` TEXT NOT NULL,
                            `voiceStyle` TEXT NOT NULL,
                            `accentColor` INTEGER NOT NULL,
                            `voiceId` TEXT NOT NULL DEFAULT 'zh_male_calm',
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE `storyboard_shots` (
                            `id` TEXT NOT NULL,
                            `episodeId` TEXT NOT NULL,
                            `projectId` TEXT NOT NULL,
                            `shotIndex` INTEGER NOT NULL,
                            `scaleName` TEXT NOT NULL,
                            `cameraMovementName` TEXT NOT NULL,
                            `characterIdsJson` TEXT NOT NULL,
                            `visualPrompt` TEXT NOT NULL,
                            `dialogue` TEXT NOT NULL,
                            `emotionMood` TEXT NOT NULL,
                            `durationSeconds` INTEGER NOT NULL,
                            `firstFrameUrl` TEXT NOT NULL,
                            `lastFrameUrl` TEXT NOT NULL,
                            `providerId` TEXT NOT NULL,
                            `modelName` TEXT NOT NULL,
                            `statusName` TEXT NOT NULL,
                            `progressPercent` INTEGER NOT NULL,
                            `remoteTaskId` TEXT NOT NULL,
                            `remoteVideoUrl` TEXT NOT NULL,
                            `localVideoPath` TEXT NOT NULL,
                            `errorMessage` TEXT NOT NULL,
                            `updatedAt` INTEGER NOT NULL,
                            `sceneId` TEXT NOT NULL DEFAULT '',
                            `keyframeLocalPath` TEXT NOT NULL DEFAULT '',
                            `localAudioPath` TEXT NOT NULL DEFAULT '',
                            `audioDurationMs` INTEGER NOT NULL DEFAULT 0,
                            `lipSyncedVideoPath` TEXT NOT NULL DEFAULT '',
                            `remotePollEndpoint` TEXT NOT NULL DEFAULT '',
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `character_assets`
                        (`id`, `projectId`, `name`, `roleTag`, `appearancePrompt`, `wardrobePrompt`, `referenceImageUrl`, `voiceStyle`, `accentColor`, `voiceId`)
                        VALUES ('c1', 'p1', '陆沉舟', '男主', '冷峻', '西装', '', '低沉', 0, 'zh_male_calm')
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `storyboard_shots`
                        (`id`, `episodeId`, `projectId`, `shotIndex`, `scaleName`, `cameraMovementName`, `characterIdsJson`, `visualPrompt`, `dialogue`, `emotionMood`, `durationSeconds`, `firstFrameUrl`, `lastFrameUrl`, `providerId`, `modelName`, `statusName`, `progressPercent`, `remoteTaskId`, `remoteVideoUrl`, `localVideoPath`, `errorMessage`, `updatedAt`)
                        VALUES ('s1', 'e1', 'p1', 1, 'MS', 'PUSH_IN', '[]', '雨夜街头', '台词', '紧张', 5, '', '', 'local_demo', '', 'DRAFT', 0, '', '', '', '', 1000)
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
        try {
            val sqlDb = helper.writableDatabase
            DramaDatabase.MIGRATION_2_3.migrate(sqlDb)

            sqlDb.query(
                "SELECT voiceReferencePath, voiceReferenceUrl, outfitState FROM character_assets WHERE id = 'c1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("", cursor.getString(0))
                assertEquals("", cursor.getString(1))
                assertEquals("", cursor.getString(2))
            }

            sqlDb.query(
                "SELECT sfxCue, transitionType FROM storyboard_shots WHERE id = 's1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("", cursor.getString(0))
                assertEquals("cut", cursor.getString(1))
            }
        } finally {
            helper.close()
        }

        val roomDb = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = roomDb.dramaDao()
            dao.upsertCharacter(character.toEntity())
            dao.upsertShot(shot.toEntity())

            val loadedChar = dao.getCharacters("proj_v3").single().toDomain()
            val loadedShot = dao.getShot("shot_v3")?.toDomain()
            assertEquals(character, loadedChar)
            assertEquals(shot, loadedShot)
        } finally {
            roomDb.close()
        }
    }
}
