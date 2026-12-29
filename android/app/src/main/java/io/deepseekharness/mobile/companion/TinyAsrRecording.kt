package io.deepseekharness.mobile.companion

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/** Model files are installed only on explicit selection, never by the microphone path. */
internal object TinyAsrModels {
    private const val REV = "ded454fb883c967cbb970a866170ada4b7f85fc9"
    private const val ROOT = "https://raw.githubusercontent.com/dkaraush/tinyasr/$REV/models/"
    private data class Pack(val name: String, val bytes: Long, val sha256: String)
    private val model = Pack("zh.tzf", 49852403, "77e634e6b16298862169df056b9f279dc9d4fd13f982eccc4f690c86a35e1bdd")
    private val vad = Pack("silero_vad.onnx", 2204103, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31")
    private fun directory(context: Context) = File(context.noBackupFilesDir, "tinyasr-$REV")
    fun paths(context: Context): Pair<File, File> {
        val dir = directory(context)
        return File(dir, model.name) to File(dir, vad.name)
    }
    fun ready(context: Context): Boolean {
        val (m, v) = paths(context)
        return m.isFile && m.length() == model.bytes && v.isFile && v.length() == vad.bytes
    }

    @Synchronized
    fun install(context: Context) {
        check(TinyAsrNative.available) { "当前版本不支持 TinyASR 原生库" }
        val dir = directory(context)
        check(dir.isDirectory || dir.mkdirs()) { "无法创建语音模型目录" }
        listOf(model, vad).forEach { pack ->
            val target = File(dir, pack.name)
            if (valid(target, pack)) return@forEach
            val tmp = File(dir, pack.name + ".tmp")
            val conn = URL(ROOT + pack.name + ".gz").openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = false
            try {
                check(conn.responseCode == 200) { "模型下载失败 (HTTP ${conn.responseCode})" }
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                GZIPInputStream(conn.inputStream).use { input ->
                    tmp.outputStream().buffered().use { out ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            check(total <= pack.bytes) { "语音模型大小异常" }
                            digest.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                        }
                    }
                }
                check(total == pack.bytes && hex(digest.digest()) == pack.sha256) { "语音模型校验失败" }
                check(tmp.renameTo(target)) { "无法保存语音模型" }
            } finally {
                conn.disconnect()
                tmp.delete()
            }
        }
    }

    private fun valid(file: File, pack: Pack): Boolean {
        if (!file.isFile || file.length() != pack.bytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return hex(digest.digest()) == pack.sha256
    }
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}

internal object TinyAsrNative {
    val available: Boolean by lazy { runCatching { System.loadLibrary("whale_tinyasr") }.isSuccess }
    external fun nativeOpen(model: String, vad: String): Long
    external fun nativePush(handle: Long, pcm: ShortArray, count: Int): ByteArray?
    external fun nativeFinish(handle: Long): ByteArray?
    external fun nativeClose(handle: Long)
}

/** Only commit/replace is allowed to become the final string; partial text never submits a task. */
internal class TinyAsrText {
    private val committed = StringBuilder()
    private var partial = ""
    fun apply(events: JSONArray) {
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            when (event.optString("type")) {
                "commit" -> { appendWords(committed, event.optJSONArray("words")); partial = "" }
                "replace" -> { committed.setLength(0); appendWords(committed, event.optJSONArray("words")); partial = "" }
                "partial" -> {
                    val text = StringBuilder(committed)
                    appendWords(text, event.optJSONArray("open"))
                    appendWords(text, event.optJSONArray("tail"))
                    partial = text.toString()
                }
            }
        }
    }
    fun preview() = partial.ifBlank { finalText() }
    fun finalText() = committed.toString().trim()

    private fun appendWords(out: StringBuilder, words: JSONArray?) {
        if (words == null) return
        for (i in 0 until words.length()) {
            val word = words.getJSONObject(i)
            val text = word.optString("text")
            if (text.isEmpty()) continue
            val last = out.lastOrNull()
            val first = text.first()
            // Chinese words and punctuation have no inserted spaces; retain Latin word boundaries.
            if (last != null && last.isLetterOrDigit() && first.isLetterOrDigit() &&
                last.code < 128 && first.code < 128 && !word.optBoolean("join")) out.append(' ')
            out.append(text)
        }
    }
}

/** Microphone and inference run on separate threads so model initialization cannot lose leading speech. */
internal class TinyAsrRecording private constructor(private val record: AudioRecord, private val model: File, private val vad: File) {
    private val queue = LinkedBlockingQueue<ShortArray>(120)
    private val stopped = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val captureDone = CountDownLatch(1)
    private val done = CountDownLatch(1)
    @Volatile private var failure: Throwable? = null
    @Volatile private var result = ""
    @Volatile var partial: String = ""
        private set

    private val capture = Thread({
        try {
            val chunk = ShortArray(3200)
            var samples = 0
            while (!stopped.get()) {
                val n = record.read(chunk, 0, chunk.size)
                if (n < 0) {
                    if (!stopped.get()) error("麦克风读取失败: $n")
                    break
                }
                if (n == 0) continue
                if (stopped.get()) {
                    if (!cancelled.get() && !queue.offer(chunk.copyOf(n))) error("语音处理过慢")
                    break
                }
                check(queue.offer(chunk.copyOf(n))) { "语音处理过慢，请重试" }
                samples += n
                if (samples >= 16000 * 120) { stopped.set(true); break }
            }
        } catch (t: Throwable) {
            if (!cancelled.get()) failure = t
            stopped.set(true)
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            captureDone.countDown()
        }
    }, "whale-tinyasr-mic")

    private val decode = Thread({
        var handle = 0L
        try {
            handle = TinyAsrNative.nativeOpen(model.absolutePath, vad.absolutePath)
            check(handle != 0L) { "语音模型无法加载，请在设置中重新安装" }
            val text = TinyAsrText()
            fun apply(bytes: ByteArray?) {
                checkNotNull(bytes) { "TinyASR 识别异常" }
                text.apply(JSONArray(bytes.toString(Charsets.UTF_8)))
                partial = text.preview()
            }
            while (!cancelled.get()) {
                val pcm = queue.poll(100, TimeUnit.MILLISECONDS)
                if (pcm != null) apply(TinyAsrNative.nativePush(handle, pcm, pcm.size))
                else if (captureDone.count == 0L && queue.isEmpty()) break
            }
            if (!cancelled.get() && failure == null) {
                apply(TinyAsrNative.nativeFinish(handle))
                result = text.finalText()
            }
        } catch (t: Throwable) {
            if (!cancelled.get()) failure = t
            requestStop()
        } finally {
            if (handle != 0L) TinyAsrNative.nativeClose(handle)
            done.countDown()
        }
    }, "whale-tinyasr-decode")

    private fun requestStop() {
        if (stopped.compareAndSet(false, true)) runCatching { record.stop() }
    }
    fun cancel() {
        cancelled.set(true)
        requestStop()
        queue.clear()
    }
    fun finish(): Result<String> {
        requestStop()
        return runCatching {
            check(done.await(30, TimeUnit.SECONDS)) { "语音识别超时" }
            failure?.let { throw it }
            check(!cancelled.get()) { "录音已取消" }
            result.trim().also { check(it.isNotEmpty()) { "没听清楚，请再说一遍" } }
        }.onFailure { cancel() }
    }

    companion object {
        @SuppressLint("MissingPermission")
        fun start(context: Context): TinyAsrRecording {
            check(TinyAsrNative.available && TinyAsrModels.ready(context)) { "请先在设置中下载 TinyASR 中文模型" }
            val (model, vad) = TinyAsrModels.paths(context)
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(min > 0) { "当前设备不支持 16kHz 单声道录音" }
            val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 12800))
            try {
                check(recorder.state == AudioRecord.STATE_INITIALIZED) { "无法初始化麦克风" }
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "无法开始录音" }
                return TinyAsrRecording(recorder, model, vad).also { it.capture.start(); it.decode.start() }
            } catch (t: Throwable) {
                recorder.release()
                throw t
            }
        }
    }
}
