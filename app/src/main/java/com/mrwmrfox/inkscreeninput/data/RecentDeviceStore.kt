package com.mrwmrfox.inkscreeninput.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 最近连接过的设备（用于首页免扫码重连） */
data class RecentDevice(
    val pairingCode: String,
    val address: String,
    val name: String? = null,
    val lastConnectedAt: Long = 0L
)

/**
 * 最近设备存储：SharedPreferences + JSON，最多保留 5 条，按连接时间倒序。
 */
class RecentDeviceStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun load(): List<RecentDevice> {
        val raw = prefs.getString(KEY_DEVICES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<RecentDevice>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val code = obj.optString("pairingCode").orEmpty()
                val address = obj.optString("address").orEmpty()
                if (code.isEmpty() || address.isEmpty()) continue
                val name = obj.optString("name").orEmpty()
                result.add(
                    RecentDevice(
                        pairingCode = code,
                        address = address,
                        name = if (name.isEmpty() || name == "null") null else name,
                        lastConnectedAt = obj.optLong("lastConnectedAt", 0L)
                    )
                )
            }
            result.sortedByDescending { it.lastConnectedAt }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun upsert(device: RecentDevice) {
        val list = load()
            .filterNot { it.address.equals(device.address, ignoreCase = true) }
            .toMutableList()
        list.add(0, device)
        save(list.take(MAX_DEVICES))
    }

    fun remove(address: String) {
        save(load().filterNot { it.address.equals(address, ignoreCase = true) })
    }

    private fun save(list: List<RecentDevice>) {
        val array = JSONArray()
        list.forEach { device ->
            val obj = JSONObject()
            obj.put("pairingCode", device.pairingCode)
            obj.put("address", device.address)
            obj.put("name", device.name ?: "")
            obj.put("lastConnectedAt", device.lastConnectedAt)
            array.put(obj)
        }
        prefs.edit().putString(KEY_DEVICES, array.toString()).apply()
    }

    companion object {
        private const val PREF_NAME = "ink_screen_input_recent"
        private const val KEY_DEVICES = "devices"
        private const val MAX_DEVICES = 5
    }
}
