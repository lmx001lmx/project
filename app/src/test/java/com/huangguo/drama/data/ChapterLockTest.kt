package com.huangguo.drama.data

import android.content.Context
import android.content.ContextWrapper
import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class ChapterLockTest {
    @get:Rule val directory = TemporaryFolder()
    private val first = StoryboardShot("a", "one", "book", 1, visualPrompt = "雨", dialogue = "")
    private val other = first.copy(id = "c", episodeId = "two")
    private var shots = listOf(first, first.copy(id = "b", shotIndex = 2, status = ShotStatus.FAILED), other)
    private val dao = Proxy.newProxyInstance(DramaDao::class.java.classLoader, arrayOf(DramaDao::class.java)) { _, method, args ->
        when (method.name) {
            "getEpisodeShots" -> shots.filter { it.episodeId == args[0] }.map { it.toEntity() }
            else -> if (method.name.startsWith("observe")) emptyFlow<Any>() else error(method.name)
        }
    } as DramaDao

    private fun repository(): DramaRepository {
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory.root
        }
        return DramaRepository(dao, SecureConfigStore(context), LlmScriptGenerator(HttpAdapterSupport(OkHttpClient())),
            directory.root.resolve("exports"))
    }

    @Test fun wholeChapterLockSurvivesReloadAndUnlockLeavesOtherChaptersAlone() = runBlocking {
        val repo = repository()
        repo.setChapterShotsLocked("two", setOf("c"), true)
        val ids = setOf("a", "b")
        assertEquals(2, repo.setChapterShotsLocked("one", ids, true))
        assertEquals(0, repo.setChapterShotsLocked("one", ids, true))
        val reopened = repository()
        assertEquals(setOf("a", "b", "c"), reopened.getLockedShotIds())
        assertEquals(2, reopened.setChapterShotsLocked("one", ids, false))
        assertEquals(setOf("c"), repository().getLockedShotIds())
    }

    @Test fun partialStaleOrBusyChaptersAreNeverPartiallyLocked() = runBlocking {
        val repo = repository()
        for (ids in listOf(emptySet(), setOf("a"), setOf("a", "c"), setOf("a", "b", "deleted"))) {
            assertTrue(runCatching { repo.setChapterShotsLocked("one", ids, true) }.isFailure)
        }
        shots = shots.map { if (it.id == "b") it.copy(status = ShotStatus.SUBMITTING) else it }
        assertTrue(runCatching { repo.setChapterShotsLocked("one", setOf("a", "b"), true) }.isFailure)
        assertTrue(repo.getLockedShotIds().isEmpty())
    }
}
