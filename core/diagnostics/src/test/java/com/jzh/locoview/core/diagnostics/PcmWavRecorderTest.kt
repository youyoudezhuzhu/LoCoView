package com.jzh.locoview.core.diagnostics

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 接收端 PCM 录音的契约测试。
 *
 * 录音文件是拿来离线分析音质的，所以文件本身必须是一个**严格合法**的
 * 16-bit PCM WAV：头字段错一个字节，Audacity 就可能把采样率读错，
 * 结论也就跟着错。这里直接按 RIFF 规范逐字段校验。
 */
class PcmWavRecorderTest {

    private fun tempDir(): File =
        Files.createTempDirectory("locoview-wav-test").toFile().apply { deleteOnExit() }

    @Test
    fun writesValidWavHeaderAndSamples() {
        val dir = tempDir()
        val rec = PcmWavRecorder.create(dir, 48_000, 2)
        rec.start()
        val chunk = ByteArray(1_920) { (it % 251).toByte() } // 480 帧立体声 = 10ms
        repeat(3) { assertTrue(rec.write(chunk, 0, chunk.size)) }
        rec.stop()

        assertTrue(rec.output.isFile, "录音文件不存在: ${rec.output}")
        val bytes = rec.output.readBytes()
        assertEquals(44 + 3 * 1_920, bytes.size)
        assertEquals(3 * 1_920L, rec.bytesWritten)
        assertEquals(0L, rec.droppedBytes)

        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 3 * 1_920, bb.getInt(4)) // RIFF chunk size
        assertEquals(16, bb.getInt(16)) // fmt chunk size
        assertEquals(1, bb.getShort(20).toInt()) // PCM
        assertEquals(2, bb.getShort(22).toInt()) // 声道数
        assertEquals(48_000, bb.getInt(24))
        assertEquals(48_000 * 4, bb.getInt(28)) // byte rate
        assertEquals(4, bb.getShort(32).toInt()) // block align
        assertEquals(16, bb.getShort(34).toInt()) // bits per sample
        assertEquals(3 * 1_920, bb.getInt(40)) // data size

        // 数据区必须原样保留：录音不能做任何混音/重采样。
        assertTrue(bytes.copyOfRange(44, 44 + 1_920).contentEquals(chunk))
        assertTrue(bytes.copyOfRange(44 + 1_920, 44 + 2 * 1_920).contentEquals(chunk))
    }

    @Test
    fun stopsAcceptingWhenDurationCapReached() {
        val dir = tempDir()
        // 10ms 上限：48kHz 立体声 = 1920 字节。
        val rec = PcmWavRecorder(dir.resolve("capped.wav"), 48_000, 2, maxDurationMs = 10)
        rec.start()
        val chunk = ByteArray(1_000)
        assertTrue(rec.write(chunk, 0, chunk.size))
        repeat(4) { assertFalse(rec.write(chunk, 0, chunk.size)) }
        rec.stop()

        assertEquals(1_000L, rec.bytesWritten)
        assertTrue(rec.droppedBytes > 0)
        val bytes = rec.output.readBytes()
        assertEquals(44 + 1_000, bytes.size)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1_000, bb.getInt(40))
    }

    @Test
    fun rejectsWritesAfterStop() {
        val dir = tempDir()
        val rec = PcmWavRecorder.create(dir, 48_000, 2)
        rec.start()
        rec.stop()
        assertFalse(rec.isRecording)
        assertFalse(rec.write(ByteArray(8), 0, 8))
        assertTrue(rec.output.isFile)
    }

    @Test
    fun createNamesFileWithFormat() {
        val rec = PcmWavRecorder.create(tempDir(), 48_000, 2)
        val name = assertNotNull(rec.output.name)
        assertTrue(name.startsWith("locoview-recv-"), name)
        assertTrue(name.endsWith("-48k2ch.wav"), name)
    }
}
