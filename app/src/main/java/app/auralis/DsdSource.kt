@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.*
import androidx.media3.common.PlaybackException
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** DSF/DFFを読みながらWAVに変換する。それ以外は通常のDataSourceへ渡す */
class DsdSource(private val ctx: Context, private val normal: DataSource) : BaseDataSource(false) {
    companion object {
        fun factory(ctx: Context) = DataSource.Factory { DsdSource(ctx, DefaultDataSource(ctx, true)) }
    }
    private var source: Uri? = null
    private var file: FileInputStream? = null
    private var passthrough = false
    private var dsf = false
    private var ch = 2
    private var data = 0L
    private var blockSize = 4096
    private var bpo = 4
    private var frames = 0L
    private var pos = 0L
    private var end = 0L
    private var cacheAt = -1L
    private var out = 0 // 0=PCM 1=native 2=DoP
    private var width = 2
    private var lsbFirst = false
    private var header = ByteArray(44)
    private val cache = ByteArray(1024 * 8)
    private lateinit var table: Array<FloatArray>

    private fun read(at: Long, n: Int): ByteBuffer {
        val b = ByteBuffer.allocate(n)
        while (b.hasRemaining()) if (file!!.channel.read(b, at + b.position()) < 0) break
        b.flip(); return b
    }
    private fun tag(at: Long) = String(read(at, 4).array())

    override fun open(spec: DataSpec): Long {
        source = spec.uri
        file = runCatching { ParcelStream(ctx, spec.uri) }.getOrNull()
        val magic = if (file == null) "" else runCatching { tag(0) }.getOrDefault("")
        val dst = magic == "FRM8" && DsdHeader.parse(file!!.channel.size()) { at, n -> read(at, n).let { it.array().copyOf(it.limit()) } }.dst
        val alac = file != null && runCatching { String(read(4, 4).array()) == "ftyp" && listOf(0L, maxOf(0L, file!!.channel.size() - 262144)).any {
            val b = read(it, 262144); String(b.array(), 0, b.limit(), Charsets.ISO_8859_1).contains("alac") } }.getOrDefault(false)
        val ffmpeg = spec.uri.toString() in ctx.getSharedPreferences("state", Context.MODE_PRIVATE).getStringSet("ffmpegRetry", emptySet()).orEmpty() ||
            dst || alac || magic == "MAC " || magic == "wvpk" || magic == "FORM"
        passthrough = ffmpeg || (magic != "DSD " && magic != "FRM8")
        val mode = when { dst -> "DST→PCM変換（ネイティブDSDではない）"; ffmpeg -> "FFmpegでPCMに変換"
            !passthrough -> "DSD→PCM変換（ネイティブDSDではない）"; else -> "通常デコード" }
        ctx.getSharedPreferences("state", Context.MODE_PRIVATE).edit().putString("mode", mode).apply()
        if (passthrough) {
            val size = file?.channel?.size() ?: 0
            file?.close(); file = null
            return normal.open(if (ffmpeg) spec.withUri(convert(spec.uri, size, dst)) else spec)
        }
        transferInitializing(spec)
        dsf = magic == "DSD "
        val info = DsdHeader.parse(file!!.channel.size()) { at, n -> read(at, n).let { it.array().copyOf(it.limit()) } }
        if (info.dst) throw java.io.IOException("DST圧縮はFFmpeg側で処理する")
        ch = info.channels; data = info.dataStart; blockSize = info.blockSize
        val rate = info.rate; val bytes = info.bytesPerChannel; val lsb = info.lsbFirst
        val pref = ctx.getSharedPreferences("state", Context.MODE_PRIVATE).getString("dsdOut", "pcm")
        out = if (!Usb.ready(ctx)) 0 else if (pref == "native") 1 else if (pref == "dop") 2 else 0
        lsbFirst = lsb
        out = DsdPack.mode(out, rate, ctx.getSharedPreferences("state", Context.MODE_PRIVATE).getString("dsdBlock", ""))
        bpo = if (out == 1) 4 else if (out == 2) 2 else rate / 88200 / 8
        width = if (out == 1) 4 else 3
        val outRate = if (out == 0) 88200 else rate / (bpo * 8) + out
        if (out != 0) ctx.getSharedPreferences("state", Context.MODE_PRIVATE).edit().putString("mode", if (out == 1) "ネイティブDSD" else "DoP").apply()
        frames = bytes / bpo - 8
        if (frames <= 0) throw java.io.IOException("DSDデータが短すぎる")
        val taps = bpo * 64
        val h = DoubleArray(taps) { i ->
            val x = i - (taps - 1) / 2.0
            val w = 0.42 - 0.5 * cos(2 * PI * i / (taps - 1)) + 0.08 * cos(4 * PI * i / (taps - 1))
            w * sin(2 * PI * 30000 / rate * x) / (PI * x)
        }
        val sum = h.sum()
        table = Array(taps / 8) { k -> FloatArray(256) { v ->
            (0..7).sumOf { j -> (if (v shr (if (lsb) j else 7 - j) and 1 == 1) 1.0 else -1.0) * h[k * 8 + j] / sum }.toFloat()
        } }
        val len = frames * ch * width
        header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((len + 36).toInt()); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(ch.toShort()); putInt(outRate); putInt(outRate * ch * width)
            putShort((ch * width).toShort()); putShort((width * 8).toShort()); put("data".toByteArray()); putInt(len.toInt())
        }.array()
        if (spec.position > len + 44) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        pos = spec.position; cacheAt = -1
        end = if (spec.length == C.LENGTH_UNSET.toLong()) len + 44 else pos + spec.length
        transferStarted(spec)
        return end - pos
    }

    /** 初回だけ全体をWAVへ変換してキャッシュする */
    private fun convert(src: Uri, size: Long, dst: Boolean): Uri {
        val out = java.io.File(ctx.cacheDir, "pcm32_${src.toString().hashCode()}_$size.wav")
        if (!out.exists()) {
            ctx.cacheDir.listFiles { f -> f.name.startsWith("pcm32_") && !f.name.startsWith("pcm32_tmp_") }?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
            ctx.cacheDir.listFiles { f -> Logic.isStaleDsdTemp(f.name, System.currentTimeMillis() - f.lastModified()) }
                ?.forEach { it.delete() } // 中断で残ったもの
            val tmp = java.io.File(ctx.cacheDir, "pcm32_tmp_${System.nanoTime()}.wav")
            // content:// はFFmpegKitのSAF変換に頼らず、キャッシュへコピーしてパスで渡す
            // （クラス初期化で失敗する端末でも変換できるようにするため）
            var tmpIn: java.io.File? = null
            try {
                val input = if (src.scheme == "content") {
                    val f = java.io.File(ctx.cacheDir, "pcm32_in_${System.nanoTime()}.bin")
                    tmpIn = f
                    ctx.contentResolver.openInputStream(src)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                        ?: throw java.io.IOException("入力を開けません")
                    f.path
                } else src.path ?: throw java.io.IOException("入力パスがありません")
                val args = Logic.dsdConvertArgs(input, tmp.path, dst)
                val s = FFmpegKit.executeWithArguments(args.toTypedArray())
                if (!ReturnCode.isSuccess(s.returnCode) || !tmp.renameTo(out)) {
                    tmp.delete()
                    throw java.io.IOException("FFmpeg変換に失敗")
                }
            } catch (e: Exception) {
                tmp.delete()
                throw e
            } finally {
                tmpIn?.delete()
            }
        }
        return Uri.fromFile(out)
    }

    private fun render(start: Long) {
        val need = 1024 * bpo + table.size
        for (c in 0 until ch) {
            val from = start * bpo
            val src = ByteArray(need) { 0x69 }
            if (dsf) {
                var done = 0
                while (done < need) {
                    val i = from + done
                    val n = min(need - done, blockSize - (i % blockSize).toInt())
                    val got = read(data + (i / blockSize * ch + c) * blockSize + i % blockSize, n)
                    got.get(src, done, got.remaining())
                    done += n
                }
            } else {
                val b = read(data + from * ch, need * ch)
                for (i in 0 until b.limit() / ch) src[i] = b.get(i * ch + c)
            }
            if (out != 0) for (f in 0 until 1024) {
                val o = (f * ch + c) * width
                if (out == 1) DsdPack.native(src, f * 4, cache, o, lsbFirst)
                else DsdPack.dop(src, f * 2, cache, o, f, lsbFirst)
            } else for (f in 0 until 1024) {
                var s = 0f
                for (k in table.indices) s += table[k][src[f * bpo + k].toInt() and 255]
                val v = (s * 8388607).roundToInt().coerceIn(-8388608, 8388607)
                val o = (f * ch + c) * width
                cache[o] = v.toByte(); cache[o + 1] = (v shr 8).toByte(); cache[o + 2] = (v shr 16).toByte()
            }
        }
        cacheAt = start
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return normal.read(buffer, offset, length)
        if (length == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
        val n: Int
        if (pos < 44) {
            n = minOf(length, 44 - pos.toInt())
            header.copyInto(buffer, offset, pos.toInt(), pos.toInt() + n)
        } else {
            val block = 1024L * ch * width
            val start = (pos - 44) / block * 1024
            if (start != cacheAt) render(start)
            val at = ((pos - 44) % block).toInt()
            n = minOf(length.toLong(), block - at, end - pos).toInt()
            cache.copyInto(buffer, offset, at, at + n)
        }
        pos += n; bytesTransferred(n); return n
    }

    override fun getUri() = if (passthrough) normal.uri else source

    override fun close() {
        if (passthrough) normal.close()
        else if (file != null) { file?.close(); file = null; transferEnded() }
    }
}

private fun ParcelStream(ctx: Context, uri: Uri): FileInputStream =
    android.os.ParcelFileDescriptor.AutoCloseInputStream(ctx.contentResolver.openFileDescriptor(uri, "r")!!)
