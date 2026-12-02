package com.jzh.locoview.core.diagnostics

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 接收端 PCM 录音：把收到的 16-bit PCM 原样写成 WAV，供离线对比音质。
 *
 * 为什么需要它：爆音/杂音可能来自三段链路——共享端采集、UDP 丢包/乱序、
 * 接收端 AudioTrack 播放。诊断报告里的 `count.underruns` 只能说明 AudioTrack
 * 欠载，无法证明音频数据本身是否完整。把**收到的 PCM**直接落盘后用 Audacity
 * 等工具看波形/频谱，就能把三段分开：
 * - WAV 本身有断点/跳变 → 网络丢包或重组问题；
 * - WAV 干净但播放有爆音 → 输出链路（AudioTrack 欠载、设备）问题；
 * - WAV 与原始素材一致但仍难听 → 采集/编码参数问题。
 *
 * 设计约束：
 * - [write] 在 UDP 接收线程上调用，**绝不能阻塞**：只做拷贝入队；
 * - 真正的文件写入在独立线程 `locoview-wav-rec` 上；
 * - 队列上限约 2 秒，超出丢最旧的整块并计入 [droppedBytes]——录音是调试
 *   功能，宁可丢块也不能拖慢播放链路；
 * - WAV 头每秒回填一次长度：进程被杀时文件仍可播放（最多丢最后 1 秒）；
 * - 录制时长有上限（默认 5 分钟），防止调试开关忘关把存储写满。
 */
class PcmWavRecorder(
    val output: File,
    private val sampleRate: Int,
    private val channelCount: Int,
    maxDurationMs: Long = DEFAULT_MAX_DURATION_MS,
) {
    private val bytesPerFrame = 2 * channelCount
    private val maxDataBytes = sampleRate.toLong() * bytesPerFrame * maxDurationMs / 1000
    private val maxQueueBytes = sampleRate.toLong() * bytesPerFrame * MAX_QUEUE_MS / 1000

    private val queue = LinkedBlockingQueue<ByteArray>()
    private val queuedBytes = AtomicLong(0)
    /** 已接收（含尚未写盘）的字节数，用于时长上限。 */
    private val acceptedBytes = AtomicLong(0)
    private val writtenBytes = AtomicLong(0)
    private val dropped = AtomicLong(0)

    @Volatile private var stopRequested = false
    @Volatile private var writer: Thread? = null

    /** 已达录制时长上限，后续 [write] 一律拒收。 */
    @Volatile var capReached = false
        private set

    /** 写盘异常（若有）。由调用方决定如何上报；本类不依赖 Android 日志。 */
    @Volatile var writeError: Throwable? = null
        private set

    /** 已实际写入文件的 PCM 字节数。 */
    val bytesWritten: Long get() = writtenBytes.get()

    /** 因停止、超时或队列溢出而丢弃的字节数。 */
    val droppedBytes: Long get() = dropped.get()

    val isRecording: Boolean get() = writer?.isAlive == true && !stopRequested

    fun start() {
        if (writer != null) return
        stopRequested = false
        output.parentFile?.mkdirs()
        val t = Thread({ writeLoop() }, "locoview-wav-rec").apply { isDaemon = true }
        writer = t
        t.start()
    }

    /**
     * 入队一段 PCM（**不阻塞**，会拷贝）。
     *
     * @return false 表示录音已停止或已达到录制上限，这块数据没有写入
     */
    fun write(pcm: ByteArray, offset: Int, length: Int): Boolean {
        if (length <= 0) return true
        if (stopRequested) {
            dropped.addAndGet(length.toLong())
            return false
        }
        val accepted = acceptedBytes.addAndGet(length.toLong())
        if (accepted > maxDataBytes) {
            acceptedBytes.addAndGet(-length.toLong())
            dropped.addAndGet(length.toLong())
            capReached = true
            return false
        }
        val copy = pcm.copyOfRange(offset, offset + length)
        queue.offer(copy)
        var queued = queuedBytes.addAndGet(length.toLong())
        while (queued > maxQueueBytes && queue.size > 1) {
            val old = queue.poll() ?: break
            queued = queuedBytes.addAndGet(-old.size.toLong())
            dropped.addAndGet(old.size.toLong())
        }
        return true
    }

    /** 停止并等待写线程收尾（回填最终长度）。可重复调用。 */
    fun stop() {
        stopRequested = true
        val t = writer ?: return
        t.interrupt()
        runCatching { t.join(1_000) }
        writer = null
    }

    private fun writeLoop() {
        var raf: RandomAccessFile? = null
        try {
            val f = RandomAccessFile(output, "rw")
            raf = f
            f.setLength(0)
            f.write(header(0))
            var dataBytes = 0L
            var lastPatchNanos = System.nanoTime()
            while (true) {
                val chunk = try {
                    queue.poll(200, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    null
                }
                if (chunk == null) {
                    if (stopRequested && queue.isEmpty()) break
                } else {
                    f.write(chunk)
                    dataBytes += chunk.size
                    writtenBytes.set(dataBytes)
                    queuedBytes.addAndGet(-chunk.size.toLong())
                }
                val now = System.nanoTime()
                if (now - lastPatchNanos >= HEADER_PATCH_INTERVAL_NS) {
                    patchHeader(f, dataBytes)
                    lastPatchNanos = now
                }
            }
            patchHeader(f, dataBytes)
        } catch (t: Throwable) {
            writeError = t
            stopRequested = true
            var cleared = 0L
            while (true) {
                val leftover = queue.poll() ?: break
                cleared += leftover.size
            }
            queuedBytes.set(0)
            if (cleared > 0) dropped.addAndGet(cleared)
        } finally {
            runCatching { raf?.close() }
            writer = null
        }
    }

    private fun patchHeader(raf: RandomAccessFile, dataBytes: Long) {
        raf.seek(0)
        raf.write(header(dataBytes))
        raf.seek(HEADER_BYTES + dataBytes)
    }

    private fun header(dataBytes: Long): ByteArray {
        val b = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        // 32 位长度上限约 4GB；默认 5 分钟上限只有约 57MB，不会溢出。
        b.putInt((HEADER_BYTES - 8 + dataBytes).toInt())
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1) // PCM
        b.putShort(channelCount.toShort())
        b.putInt(sampleRate)
        b.putInt(sampleRate * bytesPerFrame)
        b.putShort(bytesPerFrame.toShort())
        b.putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataBytes.toInt())
        return b.array()
    }

    companion object {
        private const val HEADER_BYTES = 44
        private const val HEADER_PATCH_INTERVAL_NS = 1_000_000_000L
        private const val MAX_QUEUE_MS = 2_000L

        /** 默认录制上限：5 分钟（48kHz 立体声约 57.6MB）。 */
        const val DEFAULT_MAX_DURATION_MS = 5 * 60_000L

        /** 在 [dir] 下创建一个带时间戳的录音文件（48kHz 立体声约 11.5MB/分钟）。 */
        fun create(dir: File, sampleRate: Int, channelCount: Int): PcmWavRecorder {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
            val file = File(dir, "locoview-recv-$stamp-${sampleRate / 1000}k${channelCount}ch.wav")
            return PcmWavRecorder(file, sampleRate, channelCount)
        }
    }
}
