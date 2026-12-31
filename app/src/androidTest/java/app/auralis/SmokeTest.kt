package app.auralis

import android.Manifest
import android.content.ComponentName
import android.net.Uri
import android.os.Build
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** 実端末/エミュレーターで起動、再生成、実際の再生を確認する */
@RunWith(AndroidJUnit4::class)
class SmokeTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(
        *if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.POST_NOTIFICATIONS)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = ins.targetContext

    @Test fun launchesAndSurvivesRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { it.recreate(); ins.waitForIdleSync() }
    }

    @Test fun survivesBothOrientations() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            for (o in listOf(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)) {
                s.onActivity { it.requestedOrientation = o }; Thread.sleep(1500); ins.waitForIdleSync()
            }
        }
    }

    @Test fun backupRoundTrip() {
        val a = app.getSharedPreferences("t1", 0); val b = app.getSharedPreferences("t2", 0)
        a.edit().clear().putString("pl:x", "1,2").putInt("cap", 60).putLong("sleepWall", 9).commit(); b.edit().clear().commit()
        Backup.restore(b, Backup.export(a))
        assertTrue(b.getString("pl:x", "") == "1,2" && b.getInt("cap", 0) == 60 && !b.contains("sleepWall"))
    }

    @Test fun queueOperations() {
        val controller = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
            .buildAsync().get(20, TimeUnit.SECONDS)
        fun id(n: Int) = Uri.fromFile(File(app.cacheDir, "q$n.wav")).toString()
        try {
            ins.runOnMainSync {
                controller.setMediaItems(listOf(mediaItem(id(1)), mediaItem(id(2))))
            }
            Thread.sleep(1000) // 曲の登録は非同期なので、終わってから「次に再生」を送る
            ins.runOnMainSync {
                controller.sendCustomCommand(androidx.media3.session.SessionCommand("next", android.os.Bundle.EMPTY),
                    android.os.Bundle().apply { putStringArrayList("ids", arrayListOf(id(3))) })
            }
            Thread.sleep(1500)
            var order = emptyList<String>()
            ins.runOnMainSync {
                order = (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId }
                controller.clearMediaItems()
            }
            assertTrue("順番が違う: $order", order == listOf(id(1), id(3), id(2)))
        } finally { ins.runOnMainSync { controller.release() } }
    }

    private fun wav(name: String, sec: Int, hz: Int = 48000, bytes: Int = 2): String {
        val len = hz * bytes * sec
        val b = ByteBuffer.allocate(44 + len).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + len).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(1).putInt(hz).putInt(hz * bytes).putShort(bytes.toShort()).putShort((bytes * 8).toShort()).put("data".toByteArray()).putInt(len)
        return Uri.fromFile(File(app.cacheDir, name).apply { writeBytes(b.array()) }).toString()
    }

    /** 通知の中身を実際に組み立て、時間・次の曲・切り替えボタンを確かめる */
    @Test fun notificationShowsNextAndToggles() {
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val names = (1..6).map { "song$it.wav" }
        val ids = names.map { wav(it, 60) }
        val c = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync().get(20, TimeUnit.SECONDS)
        fun <T> main(f: () -> T): T { var r: T? = null; ins.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
        @Suppress("DEPRECATION")
        fun <T> view(f: (android.view.View) -> T): T = main {
            val n = nm.activeNotifications.first { it.id == PlaybackNotification.ID }.notification
            f(n.bigContentView.apply(app, android.widget.FrameLayout(app)))
        }
        fun text(id: Int) = view { it.findViewById<android.widget.TextView>(id).text.toString() }
        fun tap(id: Int) { view { it.findViewById<android.view.View>(id).performClick() }; Thread.sleep(2500) }
        fun nextName() = main { File(Uri.parse(c.getMediaItemAt(c.nextMediaItemIndex).mediaId).path!!).name }
        try {
            main { c.shuffleModeEnabled = false; c.repeatMode = 0; c.setMediaItems(ids.map { mediaItem(it) }); c.prepare(); c.play() }
            Thread.sleep(4000)
            assertTrue(text(R.id.title), text(R.id.title) == "song1.wav")
            assertTrue(text(R.id.next_title), text(R.id.next_title) == "song2.wav")
            assertTrue(text(R.id.left), Regex("残り 00:5[0-9]").matches(text(R.id.left)))
            assertTrue("バーが進まない", view { it.findViewById<android.widget.ProgressBar>(R.id.bar).progress } > 0)
            tap(R.id.shuffle)
            assertTrue("ランダムにならない", main { c.shuffleModeEnabled })
            main { c.seekTo(3, 0) }; Thread.sleep(1500)
            // 表示した「次の曲」が、実際に次に流れる曲と同じか。曲の終わりから自然に進める
            repeat(3) {
                if (main { c.hasNextMediaItem() }) {
                    val shown = text(R.id.next_title)
                    assertTrue("表示=$shown 予定=${nextName()}", shown == nextName())
                    main { c.seekTo(58_500) }; Thread.sleep(4000)
                    assertTrue("表示=$shown 実際=${text(R.id.title)}", text(R.id.title) == shown)
                }
            }
            tap(R.id.repeat); assertTrue("1曲にならない", main { c.repeatMode } == 1 && text(R.id.next_title) == "この曲をもう一度")
            tap(R.id.repeat); assertTrue("全曲にならない", main { c.repeatMode } == 2 && text(R.id.next_title) == nextName())
            tap(R.id.repeat); assertTrue("OFFにならない", main { c.repeatMode } == 0)
            tap(R.id.seek10); assertTrue("移動しない", main { c.currentPosition } in 31_000..40_000)
            tap(R.id.play); assertTrue("止まらない", !main { c.isPlaying })
            val at = text(R.id.elapsed); Thread.sleep(2500); assertTrue("停止中に時間が進む", at == text(R.id.elapsed))
            assertTrue(text(R.id.left), text(R.id.left).startsWith("残り "))
            repeat(5) { main { c.clearMediaItems(); c.shuffleModeEnabled = !c.shuffleModeEnabled; c.setMediaItems(ids.map { mediaItem(it) }) } } // 空の瞬間でも落ちない
        } finally { main { c.shuffleModeEnabled = false; c.repeatMode = 0; c.clearMediaItems(); c.release() } }
    }

    /** Direct向け出力(usb=false時は非float)・float明示ON時の再生と形式、およびOFF復帰を確かめる */
    @Test fun playsWithDirectSetting() {
        val p = app.getSharedPreferences("state", 0)
        val c = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync().get(20, TimeUnit.SECONDS)
        fun pos(): Long { var v = 0L; ins.runOnMainSync { v = c.currentPosition }; return v }
        val id = wav("direct.wav", 20, 96000, 3) // 96kHz/24bit
        val cases = listOf(
            Triple(true, false, false),  // usb=false なら direct=true でも非float
            Triple(false, true, false),  // float=true を明示すると 32bit float
            Triple(false, false, false), // OFF復帰
        )
        try {
            for ((direct, flt, usb) in cases) {
                p.edit().remove("out").putBoolean("direct", direct).putBoolean("float", flt).putBoolean("usb", usb).commit()
                Thread.sleep(1500) // 再構築を待つ
                ins.runOnMainSync { c.setMediaItem(mediaItem(id)); c.prepare(); c.play() }
                Thread.sleep(3000); val a = pos(); Thread.sleep(2000); val b = pos()
                val out = p.getString("out", "").orEmpty()
                android.util.Log.i("AuralisTest", "direct=$direct float=$flt usb=$usb $a->$b out=${out.ifEmpty { "-" }} ${p.getString("backendNow", "-")}")
                assertTrue("direct=$direct float=$flt usb=$usb 進まない: $a -> $b", b - a in 1000..3500)
                if (flt) {
                    assertTrue("float形式が落ちている: $out", out == "96000Hz 32bit float")
                } else {
                    assertTrue("非floatのはずが想定外の形式: $out", out.startsWith("96000Hz ") && !out.contains("float"))
                }
            }
        } finally {
            p.edit().putBoolean("direct", false).putBoolean("float", false).putBoolean("usb", false).commit()
            ins.runOnMainSync { c.clearMediaItems(); c.release() }
        }
    }

    @Test fun playsGeneratedWav() {
        val file = File(app.cacheDir, "test.wav")
        val len = 48000 * 2 * 3
        val b = ByteBuffer.allocate(44 + len).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + len).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16).put("data".toByteArray()).putInt(len)
        file.writeBytes(b.array())
        val controller = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
            .buildAsync().get(20, TimeUnit.SECONDS)
        try {
            ins.runOnMainSync { controller.setMediaItem(mediaItem(Uri.fromFile(file).toString())); controller.prepare(); controller.play() }
            var position = 0L
            for (i in 0 until 50) {
                Thread.sleep(200)
                ins.runOnMainSync { position = controller.currentPosition }
                if (position > 300) break
            }
            assertTrue("再生位置が進まない: $position", position > 300)
        } finally { ins.runOnMainSync { controller.release() } }
    }
}
