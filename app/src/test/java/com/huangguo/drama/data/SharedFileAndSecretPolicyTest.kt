package com.huangguo.drama.data

import com.huangguo.drama.media.writeFileAtomically
import com.huangguo.drama.media.writeTextAtomically
import com.huangguo.drama.security.SecretRedactor
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedFileAndSecretPolicyTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun redactionCoversTransportCrashAndDiagnosticCredentials() {
        val samples = listOf(
            "Authorization: Bearer baresecret123" to "baresecret123",
            "Proxy-Authorization: Basic dXNlcjpwYXNz" to "dXNlcjpwYXNz",
            "Authorization: Key provider-secret" to "provider-secret",
            "X-Api-Key: headersecret123" to "headersecret123",
            "invalid char in x-goog-api-key value: googlesecret123" to "googlesecret123",
            "{\"secondaryKey\":\"secondarysecret123\"}" to "secondarysecret123",
            "{\"password\":\"escaped\\\"password123\"}" to "password123",
            "secret=plainsecret123" to "plainsecret123",
            "https://example.org/?X-Amz-Credential=awssecret123&part=2" to "awssecret123",
            "https://example.org/?X-Cos-Signature=cossecret123" to "cossecret123",
            "https://example.org/?password=querysecret123" to "querysecret123",
            "ghp_githubsecret123" to "githubsecret123",
            "AIzaGoogleSecret01234567890123456789" to "GoogleSecret01234567890123456789",
            "sk-abcd12" to "abcd12"
        )
        for ((raw, secret) in samples) {
            val redacted = SecretRedactor.redact(raw)
            assertFalse(raw, redacted.contains(secret))
            assertTrue(raw, redacted.contains("[REDACTED]"))
        }
    }

    @Test fun redactionIsIdempotentAndPreservesOrdinaryIdentifiers() {
        val raw = "normal_episode_id=ep_001 mode=fast Authorization: Bearer private123"
        val redacted = SecretRedactor.redact(raw)
        assertTrue(redacted.contains("normal_episode_id=ep_001 mode=fast"))
        assertEquals(redacted, SecretRedactor.redact(redacted))
        assertEquals("", SecretRedactor.redact(""))
    }

    @Test fun writerFailurePreservesExistingTargetAndRemovesStaging() {
        val target = temporary.newFile("record.json").apply { writeText("old") }
        val failure = runCatching {
            writeFileAtomically(target) { out ->
                out.write("partial".toByteArray())
                throw IOException("disk failure")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("old", target.readText())
        assertEquals(listOf(target.name), temporary.root.listFiles()!!.map { it.name })
    }

    @Test fun ownershipCheckRunsAfterFlushAndBeforeReplacement() {
        val target = temporary.newFile("owned.json").apply { writeText("old") }
        var bytesValidated = false
        var replaced = false
        val failure = runCatching {
            writeFileAtomically(target,
                replace = { _, _ -> replaced = true },
                validate = { staged -> bytesValidated = staged.readText() == "complete" },
                withCommit = { throw IllegalStateException("ownership changed") }
            ) { it.write("complete".toByteArray()) }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(bytesValidated)
        assertFalse(replaced)
        assertEquals("old", target.readText())
        assertEquals(1, temporary.root.listFiles()!!.size)
    }

    @Test fun validationFailureNeverPublishesEmptyExport() {
        val target = temporary.newFile("export.cbz").apply { writeText("prior export") }
        assertTrue(runCatching {
            writeFileAtomically(target, validate = { check(it.length() > 0L) }) {}
        }.isFailure)
        assertEquals("prior export", target.readText())
        assertEquals(1, temporary.root.listFiles()!!.size)
    }

    @Test fun replacementFailurePreservesTargetAndCleansTemporaryFile() {
        val target = temporary.newFile("record.json").apply { writeText("old") }
        assertTrue(runCatching {
            writeFileAtomically(target, replace = { _, _ -> throw IOException("rename failed") }) {
                it.write("new".toByteArray())
            }
        }.isFailure)
        assertEquals("old", target.readText())
        assertEquals(1, temporary.root.listFiles()!!.size)
    }

    @Test fun concurrentWritersPublishWholeDocumentsAndLeaveNoTemporaryFiles() {
        val target = File(temporary.root, "nested/record.json")
        val documents = (0..15).map { "document:$it:" + "$it".repeat(16_384) }
        val executor = Executors.newFixedThreadPool(4)
        try {
            val results = executor.invokeAll(documents.map { text -> Callable { writeTextAtomically(target, text) } })
            results.forEach { it.get() }
            assertTrue(target.readText() in documents)
            assertEquals(listOf(target.name), target.parentFile!!.listFiles()!!.map { it.name })
        } finally {
            executor.shutdownNow()
        }
    }
}
