package com.huangguo.drama.data.remote

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Wave10MultiSpeakerAndTtsCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sampleCharacters(): List<CharacterAsset> = listOf(
        CharacterAsset(
            id = "char_linye",
            projectId = "proj_1",
            name = "林夜",
            roleTag = "男主",
            appearancePrompt = "冷峻黑衣青年",
            wardrobePrompt = "黑色风衣",
            voiceId = "voice_linye"
        ),
        CharacterAsset(
            id = "char_suwan",
            projectId = "proj_1",
            name = "苏晚",
            roleTag = "女主",
            appearancePrompt = "温婉长发女子",
            wardrobePrompt = "白色礼服",
            voiceId = "voice_suwan"
        )
    )

    // =========================================================================
    // 1. DramaRepository.parseDialogueTurns
    // =========================================================================

    @Test
    fun parseDialogueTurns_splitsMultiSpeakerWithChineseAndAsciiColons() {
        val chars = sampleCharacters()
        val dialogue = """
            林夜：你为什么会出现在这里？
            苏晚: 我等了你整整三年。
        """.trimIndent()

        val turns = DramaRepository.parseDialogueTurns(
            dialogue = dialogue,
            characters = chars,
            shotCharacterIds = listOf("char_linye", "char_suwan")
        )

        assertEquals(2, turns.size)
        assertEquals("林夜", turns[0].speakerName)
        assertEquals("char_linye", turns[0].speaker?.id)
        assertEquals("你为什么会出现在这里？", turns[0].text)

        assertEquals("苏晚", turns[1].speakerName)
        assertEquals("char_suwan", turns[1].speaker?.id)
        assertEquals("我等了你整整三年。", turns[1].text)
    }

    @Test
    fun parseDialogueTurns_fallsBackToPrimaryShotCharacterForUnknownSpeaker() {
        val chars = sampleCharacters()
        val dialogue = """
            路人甲：快看，门开了！
            苏晚：别动，让我先过去。
        """.trimIndent()

        val turns = DramaRepository.parseDialogueTurns(
            dialogue = dialogue,
            characters = chars,
            shotCharacterIds = listOf("char_suwan")
        )

        assertEquals(2, turns.size)
        assertEquals("路人甲", turns[0].speakerName)
        assertEquals("char_suwan", turns[0].speaker?.id)
        assertEquals("快看，门开了！", turns[0].text)

        assertEquals("苏晚", turns[1].speakerName)
        assertEquals("char_suwan", turns[1].speaker?.id)
        assertEquals("别动，让我先过去。", turns[1].text)
    }

    @Test
    fun parseDialogueTurns_keepsSingleTurnPassthroughWhenNoSpeakerPrefix() {
        val chars = sampleCharacters()
        val dialogue = "这一局，该由我来改写规则了。"

        val turns = DramaRepository.parseDialogueTurns(
            dialogue = dialogue,
            characters = chars,
            shotCharacterIds = listOf("char_linye")
        )

        assertEquals(1, turns.size)
        assertEquals("char_linye", turns[0].speaker?.id)
        assertEquals(dialogue, turns[0].text)
    }

    @Test
    fun parseDialogueTurns_preservesPauseTagsAndDoesNotMisparseColonInsidePauseTag() {
        val chars = sampleCharacters()
        val multiSpeaker = """
            林夜：停下！[停顿500ms]你听见了吗？
            苏晚：[停顿300ms]是脚步声。
        """.trimIndent()

        val turns = DramaRepository.parseDialogueTurns(
            dialogue = multiSpeaker,
            characters = chars,
            shotCharacterIds = listOf("char_linye", "char_suwan")
        )

        assertEquals(2, turns.size)
        assertEquals("停下！[停顿500ms]你听见了吗？", turns[0].text)
        assertEquals("[停顿300ms]是脚步声。", turns[1].text)

        val pauseTagOnlyLine = "[pause:600ms] 嘘，别出声。"
        val singleTurns = DramaRepository.parseDialogueTurns(
            dialogue = pauseTagOnlyLine,
            characters = chars,
            shotCharacterIds = listOf("char_suwan")
        )
        assertEquals(1, singleTurns.size)
        assertEquals("char_suwan", singleTurns[0].speaker?.id)
        assertEquals(pauseTagOnlyLine, singleTurns[0].text)
    }

    @Test
    fun parseDialogueTurns_blankDialogueReturnsEmptyList() {
        val turns = DramaRepository.parseDialogueTurns(
            dialogue = "   \n  ",
            characters = sampleCharacters(),
            shotCharacterIds = listOf("char_linye")
        )
        assertTrue(turns.isEmpty())
    }

    // =========================================================================
    // 2. CloudTtsService.computeSynthesisFingerprint
    // =========================================================================

    @Test
    fun computeSynthesisFingerprint_isDeterministicSha256AndSensitiveToAllInputs() {
        val audioDir = tempFolder.newFolder("audio_fp")
        val service = CloudTtsService(httpClient, audioDir)
        val refFile = File(tempFolder.root, "ref_voice.wav").apply {
            writeBytes(ByteArray(64) { 1 })
        }

        val baseConfig = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = "https://api.example.com/v1/",
            apiKey = "sk-test",
            modelName = "gpt-4o-mini-tts",
            defaultVoiceId = "alloy",
            speed = 1.0f
        )

        val fp1 = service.computeSynthesisFingerprint(
            config = baseConfig,
            voiceId = "alloy",
            canonicalEmotion = CanonicalTtsEmotion.NEUTRAL,
            text = "你好世界",
            referenceAudioPath = refFile.absolutePath,
            referenceAudioUrl = "https://cdn.example.com/ref.wav"
        )
        val fp2 = service.computeSynthesisFingerprint(
            config = baseConfig.copy(baseUrl = "https://api.example.com/v1"),
            voiceId = "alloy",
            canonicalEmotion = CanonicalTtsEmotion.NEUTRAL,
            text = "你好世界",
            referenceAudioPath = refFile.absolutePath,
            referenceAudioUrl = "https://cdn.example.com/ref.wav"
        )

        assertEquals(64, fp1.length)
        assertTrue(fp1.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(fp1, fp2)

        val fpDiffVoice = service.computeSynthesisFingerprint(
            config = baseConfig,
            voiceId = "nova",
            canonicalEmotion = CanonicalTtsEmotion.NEUTRAL,
            text = "你好世界",
            referenceAudioPath = refFile.absolutePath,
            referenceAudioUrl = "https://cdn.example.com/ref.wav"
        )
        val fpDiffSpeed = service.computeSynthesisFingerprint(
            config = baseConfig.copy(speed = 1.25f),
            voiceId = "alloy",
            canonicalEmotion = CanonicalTtsEmotion.NEUTRAL,
            text = "你好世界",
            referenceAudioPath = refFile.absolutePath,
            referenceAudioUrl = "https://cdn.example.com/ref.wav"
        )
        val fpDiffEmotion = service.computeSynthesisFingerprint(
            config = baseConfig,
            voiceId = "alloy",
            canonicalEmotion = CanonicalTtsEmotion.ANGRY,
            text = "你好世界",
            referenceAudioPath = refFile.absolutePath,
            referenceAudioUrl = "https://cdn.example.com/ref.wav"
        )
        val fpDiffText = service.computeSynthesisFingerprint(
            config = baseConfig,
            voiceId = "alloy",
            canonicalEmotion = CanonicalTtsEmotion.NEUTRAL,
            text = "你好世界！",
            referenceAudioPath = refFile.absolutePath,
            referenceAudioUrl = "https://cdn.example.com/ref.wav"
        )

        assertNotEquals(fp1, fpDiffVoice)
        assertNotEquals(fp1, fpDiffSpeed)
        assertNotEquals(fp1, fpDiffEmotion)
        assertNotEquals(fp1, fpDiffText)

        // Modifying reference audio file content changes length/mtime and therefore fingerprint
        refFile.writeBytes(ByteArray(128) { 2 })
        refFile.setLastModified(refFile.lastModified() + 5_000L)
        val fpModifiedRef = service.computeSynthesisFingerprint(
            config = baseConfig,
            voiceId = "alloy",
            canonicalEmotion = CanonicalTtsEmotion.NEUTRAL,
            text = "你好世界",
            referenceAudioPath = refFile.absolutePath,
            referenceAudioUrl = "https://cdn.example.com/ref.wav"
        )
        assertNotEquals(fp1, fpModifiedRef)
    }

    // =========================================================================
    // 3. CloudTtsService SHA-256 Cache Hit & Copy Isolation
    // =========================================================================

    @Test
    fun cancelledOwnerDoesNotCancelOrResubmitForAnotherCaller() = runTest {
        val service = CloudTtsService(httpClient, tempFolder.newFolder("cancel-owner"))
        val config = TtsModelConfig(providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("/v1").toString(), apiKey = "test", modelName = "tts-1")
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            service.synthesizeDialogue(config, "共享任务", "alloy", "first")
        }
        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { service.synthesizeDialogue(config, "共享任务", "alloy", "second") }.exceptionOrNull()
        }
        owner.cancelAndJoin()
        assertTrue(waiter.await() is java.io.IOException)
        assertTrue(server.requestCount <= 1)
    }

    @Test
    fun concurrentSynthesisSharesOnePostButGivesEachCallerItsOwnCopy() = runTest {
        val dir = tempFolder.newFolder("parallel")
        val config = TtsModelConfig(providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("/v1").toString(), apiKey = "test", modelName = "tts-1")
        val bytes = "ID3abcdefghijklmno".toByteArray()
        repeat(4) { server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(bytes))) }
        val results = List(4) {
            async { CloudTtsService(httpClient, dir).synthesizeDialogue(config, "共享一句话", "alloy", "same") }
        }.awaitAll()
        assertEquals(1, server.requestCount)
        assertEquals(1, results.count { !it.cacheHit })
        assertEquals(4, results.map { it.audioFile.canonicalPath }.distinct().size)
        assertTrue(results.first().audioFile.delete())
        results.drop(1).forEach { assertArrayEquals(bytes, it.audioFile.readBytes()) }
    }

    @Test
    fun synthesizeDialogue_hitsCacheWithoutExtraNetworkCallAndIsolatesReturnedFile() = runTest {
        val audioDir = tempFolder.newFolder("audio_cache_remote")
        val service = CloudTtsService(httpClient, audioDir)
        val fakeMp3Bytes = byteArrayOf(
            0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x10, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(fakeMp3Bytes))
        )

        val cfg = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("/v1").toString(),
            apiKey = "sk-cache-test",
            modelName = "gpt-4o-mini-tts",
            defaultVoiceId = "alloy",
            speed = 1.0f
        )

        // 1st call: network miss, populates tts_cache
        val first = service.synthesizeDialogue(
            config = cfg,
            text = "缓存命中测试台词",
            voiceId = "alloy",
            outputBaseName = "turn_1",
            emotion = "neutral"
        )
        assertFalse(first.cacheHit)
        assertTrue(first.usedRemote)
        assertEquals(1, server.requestCount)
        assertTrue(first.audioFile.exists())
        assertArrayEquals(fakeMp3Bytes, first.audioFile.readBytes())

        val cacheDir = File(audioDir, "tts_cache")
        assertTrue(cacheDir.exists() && cacheDir.isDirectory)
        val cachedFiles = cacheDir.listFiles { f -> f.isFile && f.extension == "mp3" }.orEmpty()
        assertEquals(1, cachedFiles.size)
        val sharedCacheFile = cachedFiles.first()

        // 2nd call: cache hit, zero additional HTTP requests
        val second = service.synthesizeDialogue(
            config = cfg,
            text = "缓存命中测试台词",
            voiceId = "alloy",
            outputBaseName = "turn_2",
            emotion = "neutral"
        )
        assertTrue(second.cacheHit)
        assertTrue(second.usedRemote)
        assertEquals(1, server.requestCount)
        assertTrue(second.audioFile.exists())
        assertArrayEquals(fakeMp3Bytes, second.audioFile.readBytes())

        // Copy isolation: returned file must NOT be the shared cache file
        assertNotEquals(sharedCacheFile.canonicalPath, second.audioFile.canonicalPath)

        // Simulating caller finally-cleanup deleting returned output must NOT delete cache entry
        assertTrue(second.audioFile.delete())
        assertTrue(sharedCacheFile.exists())
        assertEquals(fakeMp3Bytes.size.toLong(), sharedCacheFile.length())

        // 3rd call still hits cache cleanly
        val third = service.synthesizeDialogue(
            config = cfg,
            text = "缓存命中测试台词",
            voiceId = "alloy",
            outputBaseName = "turn_3",
            emotion = "neutral"
        )
        assertTrue(third.cacheHit)
        assertEquals(1, server.requestCount)
        assertTrue(third.audioFile.exists())
        assertArrayEquals(fakeMp3Bytes, third.audioFile.readBytes())
    }

    @Test
    fun synthesizeDialogue_prunesOldestCacheEntriesWhenExceeding200Files() = runTest {
        val audioDir = tempFolder.newFolder("audio_cache_prune")
        val cacheDir = File(audioDir, "tts_cache").apply { mkdirs() }
        val baseTime = System.currentTimeMillis() - 1_000_000L

        // Pre-populate 205 dummy cache files with staggered modification timestamps
        for (i in 0 until 205) {
            val f = File(cacheDir, "old_entry_%04d.mp3".format(i))
            f.writeBytes(byteArrayOf(1, 2, 3, 4))
            f.setLastModified(baseTime + i * 1_000L)
        }

        val service = CloudTtsService(httpClient, audioDir)
        val localCfg = TtsModelConfig(
            providerType = TtsProviderType.LOCAL_SYNTH_TTS,
            baseUrl = "",
            apiKey = "",
            modelName = "local",
            defaultVoiceId = "default",
            speed = 1.0f
        )

        val result = service.synthesizeDialogue(
            config = localCfg,
            text = "触发缓存淘汰的全新台词",
            voiceId = "default",
            outputBaseName = "prune_trigger"
        )
        assertFalse(result.cacheHit)
        assertTrue(result.audioFile.exists())

        val remaining = cacheDir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }.orEmpty()
        assertTrue("Expected <= 200 cached files after pruning, got ${remaining.size}", remaining.size <= 200)
        assertFalse("Oldest cache file should have been pruned", File(cacheDir, "old_entry_0000.mp3").exists())
    }
}
