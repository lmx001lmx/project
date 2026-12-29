package com.huangguo.drama.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class WebtoonBatchDirectorAndPoseTemplateTest {

    @Test
    fun wardrobeProgressionStagesStepSmoothlyAcrossSceneShots() {
        assertEquals(emptyList<WardrobeDishevelment>(), computeWardrobeProgressionStages(0))
        assertEquals(listOf(WardrobeDishevelment.SLIGHTLY_LOOSE), computeWardrobeProgressionStages(1))

        val four = computeWardrobeProgressionStages(4)
        assertEquals(
            listOf(
                WardrobeDishevelment.NEAT,
                WardrobeDishevelment.SLIGHTLY_LOOSE,
                WardrobeDishevelment.DISHEVELED_FLUSHED,
                WardrobeDishevelment.HEAVY_TENSION
            ),
            four
        )

        val eight = computeWardrobeProgressionStages(8)
        assertEquals(8, eight.size)
        assertEquals(WardrobeDishevelment.NEAT, eight.first())
        assertEquals(WardrobeDishevelment.HEAVY_TENSION, eight.last())
        for (i in 1 until eight.size) {
            assertTrue("仪态递进应保持单调不退回", eight[i].ordinal >= eight[i - 1].ordinal)
        }
    }

    @Test
    fun poseTemplateManifestRoundTripsAndFiltersMissingImages() {
        val dir = createTempDirectory("pose_tpl_test").toFile()
        try {
            val existingImg = File(dir, "pose_1.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val missingImg = File(dir, "missing.png")
            val manifest = File(dir, "templates.json")

            val validTpl = WebtoonPoseTemplate(
                id = "pose_1",
                name = "深夜壁咚",
                categoryTag = "壁咚",
                imagePath = existingImg.absolutePath,
                cameraAngle = ShotCameraAngle.LOW_ANGLE,
                panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
                twoShotStaging = TwoShotStaging.WALL_PIN
            )
            val staleTpl = WebtoonPoseTemplate(
                id = "pose_2",
                name = "已删除图",
                categoryTag = "通用构图",
                imagePath = missingImg.absolutePath
            )

            writePoseTemplateList(manifest, listOf(validTpl, staleTpl))
            val loaded = readPoseTemplateList(manifest)

            assertEquals(1, loaded.size)
            assertEquals("pose_1", loaded[0].id)
            assertEquals("深夜壁咚", loaded[0].name)
            assertEquals(TwoShotStaging.WALL_PIN, loaded[0].twoShotStaging)
            assertEquals(ShotCameraAngle.LOW_ANGLE, loaded[0].cameraAngle)
        } finally {
            dir.deleteRecursively()
        }
    }
}
