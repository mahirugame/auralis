package app.auralis

import android.app.admin.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build

/** 端末管理者。ポリシーは要求しない */
class Admin : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) { AdminDiag.log(context, "有効化された") }
    override fun onDisabled(context: Context, intent: Intent) { AdminDiag.log(context, "無効化された") }
}

object AdminDiag {
    fun log(c: Context, m: String) {
        val p = c.getSharedPreferences("state", Context.MODE_PRIVATE)
        p.edit().putString("adminLog", (listOf("${java.util.Date()} $m") + p.getString("adminLog", "").orEmpty().lines()).take(60).joinToString("\n")).apply()
    }

    /** PM(登録内容)、XML解析、DPM(有効化状態)を分けて調べる */
    fun report(c: Context): String {
        val pm = c.packageManager
        val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val me = ComponentName(c, Admin::class.java)
        val q = Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED)
        fun mine() = pm.queryBroadcastReceivers(Intent(q).setPackage(c.packageName), PackageManager.GET_META_DATA)
        fun step(name: String, f: () -> Any?) = "$name: " +
            runCatching { f().toString() }.getOrElse { "例外 ${it.javaClass.simpleName}: ${it.message}" }
        return listOf(
            step("版") { pm.getPackageInfo(c.packageName, 0).versionName },
            step("端末") { "${Build.MANUFACTURER} ${Build.MODEL} API ${Build.VERSION.SDK_INT}" },
            step("device_admin機能") { pm.hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN) },
            step("PM Receiver") { pm.getReceiverInfo(me, PackageManager.GET_META_DATA).let {
                "enabled=${it.enabled} exported=${it.exported} permission=${it.permission} meta=${it.metaData?.getInt("android.app.device_admin")}" } },
            step("PM 自アプリ検索") { mine().map { it.activityInfo.name } },
            step("PM 全体検索に含まれる") { pm.queryBroadcastReceivers(q, PackageManager.GET_META_DATA).any { it.activityInfo.packageName == c.packageName } },
            step("XML解析") { "成功 visible=" + DeviceAdminInfo(c, mine().first()).isVisible },
            step("DPM 有効") { dpm.isAdminActive(me) },
            step("DPM 有効な管理者一覧") { dpm.activeAdmins?.map { it.flattenToShortString() } }
        ).joinToString("\n")
    }
}
