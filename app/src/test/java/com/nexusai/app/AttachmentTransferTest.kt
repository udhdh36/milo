package com.nexusai.app

import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.AttachmentUploadStatus
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.runtime.MiloRemoteClient.UploadAttachmentOutcome
import com.nexusai.app.state.UploadAttempts
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AttachmentTransferTest {
    private val attachment = ComposerAttachment("a", AttachmentKind.FILE, "test.bin")
    private val chunk = 512 * 1024

    @Test fun shortReadsAndExactBoundariesPreserveEveryByte() {
        for (size in listOf(1, chunk - 1, chunk, chunk + 1, 2 * chunk, 2 * chunk + 3)) {
            val bytes = ByteArray(size) { it.toByte() }
            val input = object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(317, len))
            }
            val output = ByteArrayOutputStream()
            val progress = mutableListOf<Pair<Long, Long>>()
            val result = MiloRemoteClient.uploadChunks(input, -1, attachment, AtomicBoolean(),
                { sent, total -> progress.add(sent to total) }, { fail("unexpected abort") }
            ) { offset, data, eof ->
                assertEquals(output.size().toLong(), offset)
                output.write(Base64.getDecoder().decode(data))
                assertEquals(output.size() == size, eof)
                JSONObject().put("ok", true).put("result", JSONObject().put("done", eof)
                    .put("sizeBytes", output.size()).put("localPath", "/tmp/file"))
            }
            assertTrue(result is UploadAttachmentOutcome.Success)
            assertArrayEquals(bytes, output.toByteArray())
            assertEquals(size.toLong() to size.toLong(), progress.last())
            assertTrue(progress.dropLast(1).all { it.second == 0L })
            assertEquals((size + chunk - 1) / chunk, progress.size)
        }
    }

    @Test fun readErrorTruncationCancellationAndBadAckCloseAndAbortPartialUpload() {
        for (mode in listOf("read", "short", "cancel", "ack", "timeout")) {
            var closed = false
            var calls = 0
            var aborts = 0
            val flag = AtomicBoolean()
            val input = object : ByteArrayInputStream(ByteArray(chunk + 3)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (mode == "read" && calls == 1) throw IOException()
                    return super.read(b, off, len)
                }
                override fun close() { closed = true }
            }
            val result = MiloRemoteClient.uploadChunks(input, chunk + 4L, attachment, flag, null, { aborts++ }) { _, _, eof ->
                calls++
                assertFalse(eof)
                if (mode == "cancel") flag.set(true)
                if (mode == "timeout") null else JSONObject().put("ok", true)
                    .put("result", JSONObject().put("done", mode == "ack"))
            }
            if (mode == "cancel") assertSame(UploadAttachmentOutcome.Cancelled, result)
            else assertTrue(result is UploadAttachmentOutcome.Failure)
            assertEquals(1, calls)
            assertEquals(1, aborts)
            assertTrue(closed)
        }
    }

    @Test fun staleWorkersCannotPublishOrFinishRetries() {
        val uploads = UploadAttempts()
        val first = uploads.start("a")
        val second = uploads.start("a")
        assertTrue(first.get())
        assertFalse(uploads.finish("a", first))
        assertTrue(uploads.isCurrent("a", second))
        uploads.cancel("a")
        assertTrue(second.get())
        assertFalse(uploads.finish("a", second))
        val third = uploads.start("a")
        assertTrue(uploads.finish("a", third))
        assertFalse(uploads.isCurrent("a", third))
    }

    @Test fun unknownSizeNeverShowsFalsePercentage() {
        val att = attachment.copy(uploadStatus = AttachmentUploadStatus.UPLOADING, uploadedBytes = 4096, uploadProgress = 1f)
        assertFalse(att.formattedUploadProgressLabel()!!.contains("%"))
        assertTrue(att.copy(sizeBytes = 8192, uploadProgress = 0.5f).formattedUploadProgressLabel()!!.contains("50%"))
    }
}
