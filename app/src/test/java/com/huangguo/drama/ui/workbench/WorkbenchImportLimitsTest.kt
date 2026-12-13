package com.huangguo.drama.ui.workbench

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream

class WorkbenchImportLimitsTest {
    @Test
    fun textLimitUsesBytesAndRejectsEmptyInput() = runTest {
        val text = "章节"
        assertEquals(text, text.byteInputStream().readWorkbenchText(6L))
        assertTrue(runCatching { text.byteInputStream().readWorkbenchText(5L) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { "".byteInputStream().readWorkbenchText() }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun cancellationAfterPartialCopyDeletesStagedFile() = runTest {
        val file = File.createTempFile("novel_import_", ".txt")
        val source = object : InputStream() {
            var started = false
            override fun read(): Int = error("unexpected unbuffered read")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (started) throw CancellationException("cancelled")
                started = true
                bytes[offset] = 1
                return 1
            }
        }
        try {
            val failure = runCatching { source.stageWorkbenchImport(file, "txt") }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }
}
