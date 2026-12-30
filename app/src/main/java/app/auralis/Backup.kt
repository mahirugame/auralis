package app.auralis

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** 設定、プレイリスト、履歴などを型付きJSONで保存・復元する */
object Backup {
    fun export(p: SharedPreferences): String {
        val o = JSONObject()
        for ((k, v) in p.all) {
            val t = when (v) { is String -> "s"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is Boolean -> "b"; else -> continue }
            o.put(k, JSONArray().put(t).put(v.toString()))
        }
        return o.toString()
    }
    /** 全項目を読めた場合だけ反映する */
    fun restore(p: SharedPreferences, text: String): Int {
        val o = JSONObject(text)
        val e = p.edit()
        var n = 0
        for (k in o.keys()) {
            if (!Logic.restorable(k)) continue
            val a = o.getJSONArray(k)
            val v = a.getString(1)
            when (a.getString(0)) {
                "s" -> e.putString(k, v); "i" -> e.putInt(k, v.toInt()); "l" -> e.putLong(k, v.toLong())
                "f" -> e.putFloat(k, v.toFloat()); "b" -> e.putBoolean(k, v.toBoolean()); else -> error("不明な型")
            }
            n++
        }
        // 復元でUSB直接出力の音量が上がらないようにする
        if (o.has("usbDb")) e.putInt("usbDb", Logic.restoredDb(p.getInt("usbDb", -30), o.getJSONArray("usbDb").getString(1).toInt()))
        e.putBoolean("restored", true)
        e.apply()
        return n
    }
}
