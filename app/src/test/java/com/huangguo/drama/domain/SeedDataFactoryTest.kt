package com.huangguo.drama.domain

import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.domain.model.ComicAspectRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeedDataFactoryTest {

    @Test
    fun `seed bundle provides scenes and links shots to existing characters and scenes`() {
        val bundle = SeedDataFactory.createSeedBundle(now = 1_700_000_000_000L)
        val project = bundle.projects.single()

        assertEquals("proj_comic_starter", project.id)
        assertEquals(ComicAspectRatio.PORTRAIT_3_4.ratio, project.aspectRatio)
        assertTrue(project.storyBibleNotes.length >= 20)

        val characterIds = bundle.characters.map { it.id }.toSet()
        val sceneIds = bundle.scenes.map { it.id }.toSet()
        assertEquals(2, sceneIds.size)
        assertEquals(bundle.scenes.size, sceneIds.size)
        assertEquals(bundle.characters.size, characterIds.size)
        assertTrue(bundle.scenes.all { it.projectId == project.id && it.id.isNotBlank() })
        assertTrue(bundle.scenes.all { it.name.isNotBlank() && it.environmentPrompt.isNotBlank() })
        assertTrue(bundle.scenes.all { it.referenceImageUrl.isBlank() && it.localImagePath.isBlank() })
        assertTrue(bundle.characters.all { it.projectId == project.id && it.id.isNotBlank() })

        assertTrue(bundle.episodes.isNotEmpty())
        assertTrue(bundle.episodes.all { it.projectId == project.id && it.sourceNovelText.isNotBlank() })
        val episodeIds = bundle.episodes.map { it.id }.toSet()

        assertTrue(bundle.shots.isNotEmpty())
        bundle.shots.forEach { shot ->
            assertEquals(project.id, shot.projectId)
            assertTrue(shot.episodeId in episodeIds)
            assertTrue(shot.characterIds.isNotEmpty() && shot.characterIds.all { it in characterIds })
            assertTrue(shot.sceneId in sceneIds)
            assertTrue(shot.visualPrompt.isNotBlank())
            assertTrue(shot.narration.isNotBlank() || shot.dialogue.isNotBlank())
        }
        assertEquals(sceneIds, bundle.shots.map { it.sceneId }.toSet())
    }
}
