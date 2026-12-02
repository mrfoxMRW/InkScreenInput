package com.mrwmrfox.inkscreeninput

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.mrwmrfox.inkscreeninput.ble.BleController
import com.mrwmrfox.inkscreeninput.ble.BleFrameCodec
import com.mrwmrfox.inkscreeninput.data.RecentDevice
import com.mrwmrfox.inkscreeninput.data.RecentDeviceStore
import com.mrwmrfox.inkscreeninput.ui.MessageAction
import com.mrwmrfox.inkscreeninput.ui.Screen
import com.mrwmrfox.inkscreeninput.ui.SendUiState
import com.mrwmrfox.inkscreeninput.ui.UiMessage
import com.mrwmrfox.inkscreeninput.ui.UiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import com.mrwmrfox.inkscreeninput.ble.BleController.SendOutcome

/**
 * 页面编排 + BLE 控制的粘合层。
 *
 * 它把 [BleController] 的状态机回调翻译成 UI 状态，并把用户操作翻译成 BLE 动作，
 * 保证「连接页进度 → 输入页」这类跳转只在这里发生。
 */
class MainViewModel(application: Application) : AndroidViewModel(application), BleController.Listener {

    private val store = RecentDeviceStore(application)
    private val controller = BleController(application)

    private val _uiState = MutableStateFlow(
        UiState(
            recentDevices = store.load(),
            bluetoothEnabled = controller.isBluetoothEnabled()
        )
    )
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val messageIdGenerator = AtomicLong(0L)

    /** 当前已锁定的设备地址 / 名字（由扫描回调给出，连接成功后写入最近设备） */
    private var pendingAddress: String = ""
    private var pendingName: String? = null

    init {
        controller.setListener(this)
    }

    // ---------------------------------- 页面跳转 ----------------------------------

    fun openScanner() {
        update { it.copy(screen = Screen.SCAN) }
    }

    /** 首页右上角「关于」：展示版权声明与完整许可证 */
    fun openAbout() {
        update { it.copy(screen = Screen.ABOUT) }
    }

    fun backToHome() {
        if (_uiState.value.screen == Screen.CONNECT) {
            controller.disconnect()
        }
        update {
            it.copy(
                screen = Screen.HOME,
                phaseLabel = "",
                connectHint = "",
                scanTimedOut = false
            )
        }
    }

    /** 扫码页解析成功（XTINPUT:1:XXXX）后进入连接页 */
    fun onQrCodeScanned(pairingCode: String) {
        pendingAddress = ""
        pendingName = null
        update {
            it.copy(
                screen = Screen.CONNECT,
                pairingCode = pairingCode,
                phaseLabel = "正在扫描",
                connectHint = "正在查找设备 $pairingCode…",
                scanTimedOut = false,
                sendState = SendUiState.Idle
            )
        }
        controller.startPairing(pairingCode)
    }

    /** 首页点击「最近连接的设备」，免扫码直接重连 */
    fun reconnect(device: RecentDevice) {
        pendingAddress = device.address
        pendingName = device.name
        update {
            it.copy(
                screen = Screen.CONNECT,
                pairingCode = device.pairingCode,
                phaseLabel = "正在连接",
                connectHint = "正在连接上次的设备 ${device.pairingCode}…",
                scanTimedOut = false,
                sendState = SendUiState.Idle
            )
        }
        controller.connectDirectly(device.pairingCode, device.address)
    }

    /** 连接页「重新扫描」 */
    fun retryConnect() {
        val code = _uiState.value.pairingCode
        if (code.isBlank()) {
            update { it.copy(screen = Screen.HOME) }
            return
        }
        update {
            it.copy(
                phaseLabel = "正在扫描",
                connectHint = "正在查找设备 $code…",
                scanTimedOut = false
            )
        }
        controller.startPairing(code)
    }

    /** 连接页「取消」 */
    fun cancelConnect() {
        controller.disconnect()
        update {
            it.copy(
                screen = Screen.HOME,
                phaseLabel = "",
                connectHint = "",
                scanTimedOut = false,
                sendState = SendUiState.Idle,
                message = messageOf("已取消连接")
            )
        }
    }

    /** 输入页「断开连接」 */
    fun disconnect() {
        controller.disconnect()
        update {
            it.copy(
                screen = Screen.HOME,
                phaseLabel = "",
                connectHint = "",
                sendState = SendUiState.Idle,
                message = messageOf("已断开连接")
            )
        }
    }

    // ---------------------------------- 发送 ----------------------------------

    fun sendText(text: String) {
        if (text.isBlank()) {
            update { it.copy(sendState = SendUiState.Result(false, "请先输入要发送的文字")) }
            return
        }

        val bytes = BleFrameCodec.utf8ByteCount(text)
        if (bytes > BleFrameCodec.MAX_TOTAL_BYTES) {
            val overflow = bytes - BleFrameCodec.MAX_TOTAL_BYTES
            update {
                it.copy(sendState = SendUiState.Result(false, "文字太长：超出 $overflow 字节，已阻止发送"))
            }
            return
        }

        if (!controller.isConnected()) {
            update {
                it.copy(
                    screen = Screen.HOME,
                    message = messageOf("连接已断开，请重新扫码")
                )
            }
            return
        }

        // 发送中直接忽略，避免连续点击导致重复发送
        if (_uiState.value.sendState is SendUiState.Sending) return

        controller.sendText(text)
    }

    // ---------------------------------- 生命周期 / 蓝牙状态 ----------------------------------

    /** 从后台回到前台：校验连接真实性，不显示假的「已连接」 */
    fun onAppResumed() {
        val enabled = controller.isBluetoothEnabled()
        if (_uiState.value.bluetoothEnabled != enabled) {
            update { it.copy(bluetoothEnabled = enabled) }
        }
        controller.checkLinkOnResume()
    }

    fun onBluetoothAdapterStateChanged(enabled: Boolean) {
        update { it.copy(bluetoothEnabled = enabled) }
        if (enabled) {
            update { it.copy(message = messageOf("蓝牙已打开")) }
        } else {
            controller.handleBluetoothDisabled()
        }
    }

    fun consumeMessage(id: Long) {
        if (_uiState.value.message?.id == id) {
            update { it.copy(message = null) }
        }
    }

    override fun onCleared() {
        controller.release()
        super.onCleared()
    }

    // ---------------------------------- BleController.Listener ----------------------------------

    override fun onBluetoothDisabled() {
        update {
            it.copy(
                bluetoothEnabled = false,
                message = messageOf(
                    text = "请打开蓝牙后再连接墨水屏",
                    actionLabel = "打开蓝牙设置",
                    action = MessageAction.BLUETOOTH_SETTINGS
                )
            )
        }
    }

    override fun onStateChanged(state: BleController.State) {
        val label = when (state) {
            BleController.State.IDLE -> ""
            BleController.State.SCANNING -> "正在扫描"
            BleController.State.CONNECTING -> "正在连接"
            BleController.State.DISCOVERING -> "正在发现服务"
            BleController.State.READY -> "已连接"
            BleController.State.SENDING -> "正在发送"
            BleController.State.ERROR -> "连接异常"
        }
        update { it.copy(phaseLabel = label) }
    }

    override fun onScanTimeout() {
        update {
            it.copy(
                scanTimedOut = true,
                phaseLabel = "",
                connectHint = "没找到设备。请确认墨水屏还停在配对页面，并且离手机 3 米以内"
            )
        }
    }

    override fun onDeviceResolved(address: String, name: String?) {
        pendingAddress = address
        pendingName = name
    }

    override fun onReady(mtu: Int, address: String, name: String?) {
        if (address.isNotBlank()) pendingAddress = address
        if (name != null) pendingName = name

        val code = _uiState.value.pairingCode
        if (code.isNotBlank() && pendingAddress.isNotBlank()) {
            store.upsert(
                RecentDevice(
                    pairingCode = code,
                    address = pendingAddress,
                    name = pendingName,
                    lastConnectedAt = System.currentTimeMillis()
                )
            )
        }

        update {
            it.copy(
                screen = Screen.INPUT,
                mtu = mtu,
                phaseLabel = "已连接",
                connectHint = "",
                scanTimedOut = false,
                sendState = SendUiState.Idle,
                recentDevices = store.load(),
                message = messageOf("已连接墨水屏（配对码 $code）")
            )
        }
    }

    override fun onConnectFailed(reason: String, willRetry: Boolean) {
        if (willRetry) {
            update { it.copy(connectHint = "$reason，正在自动重试…") }
        } else {
            update {
                it.copy(
                    screen = Screen.HOME,
                    phaseLabel = "",
                    connectHint = "",
                    scanTimedOut = false,
                    message = messageOf("连接失败：$reason")
                )
            }
        }
    }

    override fun onDisconnected(reason: String) {
        update {
            it.copy(
                screen = Screen.HOME,
                phaseLabel = "",
                connectHint = "",
                scanTimedOut = false,
                sendState = SendUiState.Idle,
                message = messageOf(reason)
            )
        }
    }

    override fun onSendProgress(sent: Int, total: Int) {
        update { it.copy(sendState = SendUiState.Sending(sent, total)) }
    }

    override fun onSendFinished(outcome: SendOutcome) {
        val success: Boolean
        val text: String
        when (outcome) {
            SendOutcome.Ok -> {
                success = true
                text = "已发送到墨水屏"
            }

            SendOutcome.TooLong -> {
                success = false
                text = "文字太长，设备没有接收"
            }

            SendOutcome.BadFrame -> {
                success = false
                text = "传输出错，请重试"
            }

            SendOutcome.NoAck -> {
                success = false
                text = "已发送，但没收到设备确认"
            }

            SendOutcome.UnknownReceipt -> {
                success = false
                text = "收到未知回执，请重试"
            }

            SendOutcome.Disconnected -> {
                success = false
                text = "连接已断开，请重新扫码"
            }

            is SendOutcome.Failed -> {
                success = false
                text = outcome.message
            }
        }

        update { it.copy(sendState = SendUiState.Result(success, text)) }

        if (outcome == SendOutcome.Disconnected) {
            update {
                it.copy(
                    screen = Screen.HOME,
                    phaseLabel = "",
                    connectHint = "",
                    message = messageOf("连接已断开，请重新扫码")
                )
            }
        }
    }

    // ---------------------------------- 工具 ----------------------------------

    private fun update(transform: (UiState) -> UiState) {
        _uiState.value = transform(_uiState.value)
    }

    private fun messageOf(
        text: String,
        actionLabel: String? = null,
        action: MessageAction? = null
    ): UiMessage = UiMessage(
        id = messageIdGenerator.incrementAndGet(),
        text = text,
        actionLabel = actionLabel,
        action = action
    )
}
