package com.mrwmrfox.inkscreeninput.ui

import com.mrwmrfox.inkscreeninput.ble.BleFrameCodec
import com.mrwmrfox.inkscreeninput.data.RecentDevice

/** 五个页面：首页 / 扫码页 / 连接页 / 输入页 / 关于页 */
enum class Screen { HOME, SCAN, CONNECT, INPUT, ABOUT }

/** 一次性提示上可携带的系统设置入口 */
enum class MessageAction { BLUETOOTH_SETTINGS, APP_SETTINGS, LOCATION_SETTINGS }

/** 顶部的 Snackbar 提示（id 用于区分是否为同一条，避免重复弹出） */
data class UiMessage(
    val id: Long,
    val text: String,
    val actionLabel: String? = null,
    val action: MessageAction? = null
)

/** 发送状态 */
sealed class SendUiState {
    object Idle : SendUiState()

    data class Sending(val sent: Int, val total: Int) : SendUiState()

    /** success=true 表示设备已确认（收到 OK） */
    data class Result(val success: Boolean, val text: String) : SendUiState()
}

/** 全局 UI 状态 */
data class UiState(
    val screen: Screen = Screen.HOME,
    val pairingCode: String = "",
    /** 连接页显示的阶段文案：正在扫描 / 正在连接 / 正在发现服务 / 已连接 */
    val phaseLabel: String = "",
    /** 连接页主提示（例如重试原因、超时排查建议） */
    val connectHint: String = "",
    /** 扫描 15 秒仍未找到设备 */
    val scanTimedOut: Boolean = false,
    val mtu: Int = BleFrameCodec.DEFAULT_MTU,
    val recentDevices: List<RecentDevice> = emptyList(),
    val sendState: SendUiState = SendUiState.Idle,
    val bluetoothEnabled: Boolean = true,
    val message: UiMessage? = null
)
