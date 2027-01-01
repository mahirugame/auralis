@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.app.PendingIntent
import android.os.Build
import android.os.SystemClock
import android.content.*
import android.hardware.usb.*
import androidx.media3.common.*
import androidx.media3.exoplayer.audio.*
import java.nio.ByteBuffer

object Usb {
    init { System.loadLibrary("auralisusb") }
    external fun open(fd: Int, hz: Int, channels: Int, bits: Int, mode: Int): Int
    external fun close()
    external fun pause(p: Boolean)
    external fun mute(m: Boolean)
    external fun flush()
    external fun played(): Long
    external fun underruns(): Long
    external fun underrunsRecent(): Long
    external fun resetUnderrunsRecent()
    external fun pending(): Boolean
    external fun write(b: ByteBuffer, off: Int, len: Int, width: Int, isFloat: Boolean, gain: Float): Int

    fun isAudio(d: UsbDevice) = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 1 }
    fun device(ctx: Context) = ctx.getSystemService(UsbManager::class.java).deviceList.values.firstOrNull { d ->
        (0 until d.interfaceCount).any { val i = d.getInterface(it) // マイク専用機器は選ばない
            i.interfaceClass == 1 && i.interfaceSubclass == 2 && (0 until i.endpointCount).any { e ->
                i.getEndpoint(e).direction == UsbConstants.USB_DIR_OUT && i.getEndpoint(e).type == UsbConstants.USB_ENDPOINT_XFER_ISOC } }
    }
    /** 大音量ノイズの原因を実機で確認できるまで無効 */
    const val DISABLED = true
    /**
     * DAC direct出力（独自ドライバ）を許可するかどうか。設定 usb が true のときだけ許可する。
     * 既定は false（OFF）で、その場合はAndroid標準のUSBオーディオ経由になる。
     * DISABLED は後方互換のため残すが、判定には使わない。
     */
    fun allowed(ctx: Context) = Logic.usbDirectAllowed(ctx.getSharedPreferences("state", Context.MODE_PRIVATE).getBoolean("usb", false))
    fun ready(ctx: Context) = allowed(ctx) &&
        device(ctx)?.let { ctx.getSystemService(UsbManager::class.java).hasPermission(it) } == true
    fun why(ctx: Context) = when {
        !ctx.getSharedPreferences("state", Context.MODE_PRIVATE).getBoolean("usb", false) -> "直接出力OFF"
        device(ctx) == null -> "出力できるUSB Audio機器がない"
        else -> "USBの使用が未許可。「USB DACの使用を許可」を押す"
    }
    fun reason(code: Int) = when (code) {
        -1, -2 -> "DACを開けない($code)"; -3 -> "周波数・ビット数・チャンネルに合う形式がない(-3)"
        -4 -> "USB転送を開始できない(-4)"; -5, -6 -> "Androidからインターフェースを取得できない($code)"
        -7 -> "代替設定に切り替えられない(-7)"; -8 -> "DACがこの周波数を受け付けない(-8)"
        -9 -> "パケット容量不足(-9)"; else -> "不明($code)"
    }
    fun request(ctx: Context) {
        val d = device(ctx) ?: return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        ctx.getSystemService(UsbManager::class.java).requestPermission(d,
            PendingIntent.getBroadcast(ctx, 0, Intent("app.auralis.USB").setPackage(ctx.packageName), flags))
    }
}

/** 末尾01Hz=ネイティブDSD、02Hz=DoP の目印つきWAVを受け取る。DSDはAndroid出力へ流さない */
class UsbSink(private val ctx: Context, private val android: AudioSink) : ForwardingAudioSink(android) {
    private val prefs = ctx.getSharedPreferences("state", Context.MODE_PRIVATE)
    private var conn: UsbDeviceConnection? = null
    private var direct = false
    private var rate = 0
    private var enc = 0
    private val width get() = when (enc) {
        C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_24BIT -> 3; C.ENCODING_PCM_32BIT -> 4; else -> 0
    }
    private var dsd = 0
    private var volume = 1f
    private var startUs = Long.MIN_VALUE
    private var ending = false
    private var playing = false
    private var muted = false
    @Volatile private var cachedCap = prefs.getInt("cap", 100).coerceIn(0, 100)
    @Volatile private var cachedUsbDb = Logic.clampUsbDb(prefs.getInt("usbDb", -30), cachedCap)
    private val dbListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, k ->
        if (k == null || k == "usbDb" || k == "cap") {
            val c = sp.getInt("cap", 100).coerceIn(0, 100)
            cachedCap = c
            cachedUsbDb = Logic.clampUsbDb(sp.getInt("usbDb", -30), c)
        }
    }
    init {
        prefs.registerOnSharedPreferenceChangeListener(dbListener)
    }

    // floatは受け付けると名乗らない(名乗るとデコーダーへfloat出力が要求される)
    private fun usbPcm(f: Format) = Usb.ready(ctx) && f.sampleMimeType == MimeTypes.AUDIO_RAW && f.pcmEncoding != C.ENCODING_PCM_FLOAT
    override fun supportsFormat(format: Format) = usbPcm(format) || super.supportsFormat(format)
    override fun getFormatSupport(format: Format) =
        if (usbPcm(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else super.getFormatSupport(format)

    private var opened = ""
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val wanted = "${inputFormat.sampleRate}/${inputFormat.channelCount}/${inputFormat.pcmEncoding}"
        if (direct && wanted == opened && Usb.ready(ctx)) { ending = false; return }
        close()
        opened = wanted
        cachedCap = prefs.getInt("cap", 100).coerceIn(0, 100)
        cachedUsbDb = Logic.clampUsbDb(prefs.getInt("usbDb", -30), cachedCap)
        if (!Usb.ready(ctx)) prefs.edit().putString("usbState", Usb.why(ctx)).apply()
        dsd = if (inputFormat.sampleRate % 100 == 1 || inputFormat.sampleRate % 100 == 2) inputFormat.sampleRate % 100 else 0
        rate = inputFormat.sampleRate - dsd
        enc = inputFormat.pcmEncoding
        if (Usb.ready(ctx) && inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW && enc != C.ENCODING_PCM_FLOAT && width != 0) {
            val m = ctx.getSystemService(UsbManager::class.java)
            prefs.edit().putLong("usbOpenAt", SystemClock.elapsedRealtime()).apply()
            conn = m.openDevice(Usb.device(ctx))
            val bits = if (enc == C.ENCODING_PCM_16BIT) 16 else if (dsd == 1) 32 else 24
            val slot = conn?.let { Usb.open(it.fileDescriptor, rate, inputFormat.channelCount, bits, dsd) } ?: -1
            direct = slot > 0
            if (direct) super.reset() // 通常出力のAudioTrackを残さない
            if (direct) { prefs.edit().putBoolean("usbActive", true).putInt("usbRate", rate).putInt("usbBits", slot * 8).putString("usbName", Usb.device(ctx)?.productName).apply(); Usb.pause(!playing); prefs.edit().putString("backendNow", "USB直接出力(libusb)").apply() }
            prefs.edit().putString("usbState", if (direct) "直接出力 ${rate}Hz ${slot * 8}bit枠 " +
                listOf("PCM", "ネイティブDSD", "DoP")[dsd] else "直接出力できないため通常出力: " + Usb.reason(slot)).apply()
        }
        if (!direct) {
            close()
            if (dsd != 0) {
                val key = DsdPack.key(dsd, rate * if (dsd == 1) 32 else 16)
                prefs.edit().putString("dsdBlock", (prefs.getString("dsdBlock", "").orEmpty() + "," + key))
                    .putBoolean("dsdRetry", true).putString("usbState", "DSD出力非対応。PCM変換で再試行").apply()
                throw AudioSink.ConfigurationException("DSD出力できません", inputFormat)
            }
            super.configure(inputFormat, specifiedBufferSize, outputChannels)
        }
    }
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!direct) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (startUs == Long.MIN_VALUE) startUs = presentationTimeUs - Usb.played() * 1_000_000 / rate
        val db = Logic.clampUsbDb(cachedUsbDb, cachedCap)
        if (dsd == 0 && db <= -60) {
            // -60dB継続中の毎バッファflush連打を防ぎ、ミュート遷移時のみ1回flushする
            if (Logic.shouldFlushOnMute(false, db, muted)) { Usb.mute(true); Usb.flush(); muted = true }
            return false
        }
        if (muted) { Usb.mute(false); muted = false }
        // 安全のため初期値は-30dB。0dBでビット一致
        val gain = if (dsd != 0) 1f else volume * Logic.dbToGain(db)
        val n = Usb.write(buffer, buffer.position(), buffer.remaining(), width, false, gain.coerceIn(0f, 1f))
        if (n < 0) { prefs.edit().putBoolean("usbLost", true).putString("lastError", Logic.oneLineError("USB closed ($n)")).apply(); throw IllegalStateException("USB closed ($n)") }
        buffer.position(buffer.position() + n)
        return !buffer.hasRemaining()
    }
    override fun getCurrentPositionUs(sourceEnded: Boolean) = if (!direct) super.getCurrentPositionUs(sourceEnded)
        else if (startUs == Long.MIN_VALUE) AudioSink.CURRENT_POSITION_NOT_SET else startUs + Usb.played() * 1_000_000 / rate
    override fun play() { playing = true; super.play(); if (direct) Usb.pause(false) }
    override fun pause() { playing = false; super.pause(); if (direct) Usb.pause(true) }
    override fun setVolume(v: Float) { volume = if (v.isNaN()) 0f else v.coerceIn(0f, 1f); super.setVolume(volume) }
    override fun playToEndOfStream() { if (direct) ending = true else super.playToEndOfStream() }
    override fun isEnded() = if (direct) ending && !Usb.pending() else super.isEnded()
    override fun hasPendingData() = if (direct) Usb.pending() else super.hasPendingData()
    override fun handleDiscontinuity() { if (direct) startUs = Long.MIN_VALUE else super.handleDiscontinuity() }
    override fun flush() {
        if (direct) {
            val stillMuted = dsd == 0 && Logic.clampUsbDb(cachedUsbDb, cachedCap) <= -60
            if (!stillMuted) Usb.mute(false)
            Usb.flush()
        }
        startUs = Long.MIN_VALUE; ending = false; muted = false; super.flush()
    }
    private fun close() { if (direct) { Usb.mute(false); Usb.close(); prefs.edit().putBoolean("usbActive", false).apply() }; direct = false; conn?.close(); conn = null; startUs = Long.MIN_VALUE; ending = false; muted = false }
    override fun reset() { close(); super.reset() }
    override fun release() { prefs.unregisterOnSharedPreferenceChangeListener(dbListener); close(); super.release() }
}
