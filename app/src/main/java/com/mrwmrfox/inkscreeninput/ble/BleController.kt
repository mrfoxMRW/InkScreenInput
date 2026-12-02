package com.mrwmrfox.inkscreeninput.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mrwmrfox.inkscreeninput.model.BleUuids
import com.mrwmrfox.inkscreeninput.model.PairingCodeParser
import com.mrwmrfox.inkscreeninput.model.ProtocolConstants

/**
 * 蓝牙连接与收发控制器。
 *
 * ============================ GATT 状态机 ============================
 * IDLE        空闲，没有任何连接/扫描
 * SCANNING    正在扫描广播，等待配对码匹配的设备
 * CONNECTING  已发起 connectGatt，等待 onConnectionStateChange
 * DISCOVERING 已连上，正在发现服务 / 订阅 notify / 协商 MTU
 * READY       一切就绪，可以发数据
 * SENDING     正在逐包发送一条消息，等回执
 * ERROR       出错（连接失败、断开、写失败），需要用户重新扫码
 *
 * 迁移规则（同一时间只允许一个 GATT 操作，Android 的 GATT 队列很小）：
 *   IDLE -> SCANNING -> CONNECTING -> DISCOVERING -> READY -> SENDING -> READY
 *   任意状态遇到异常 -> ERROR（并且一定 close()，避免连接泄漏导致下次连不上）
 * ====================================================================
 */
@SuppressLint("MissingPermission")
class BleController(private val context: Context) {

    enum class State { IDLE, SCANNING, CONNECTING, DISCOVERING, READY, SENDING, ERROR }

    /** 一条消息的最终结果（用于界面显示） */
    sealed class SendOutcome {
        /** 设备回执 OK：已确认 */
        object Ok : SendOutcome()

        /** 设备回执 TOO_LONG */
        object TooLong : SendOutcome()

        /** 设备回执 BAD_FRAME */
        object BadFrame : SendOutcome()

        /** 全部包写成功，但 3 秒内没有回执：已发送，未确认 */
        object NoAck : SendOutcome()

        /** 收到无法识别的回执 */
        object UnknownReceipt : SendOutcome()

        /** 连接已断开 */
        object Disconnected : SendOutcome()

        /** 本地或 GATT 写入失败 */
        data class Failed(val message: String) : SendOutcome()
    }

    interface Listener {
        fun onBluetoothDisabled()
        fun onStateChanged(state: State)
        fun onScanTimeout()
        fun onDeviceResolved(address: String, name: String?)
        fun onReady(mtu: Int, address: String, name: String?)
        fun onConnectFailed(reason: String, willRetry: Boolean)
        fun onDisconnected(reason: String)
        fun onSendProgress(sent: Int, total: Int)
        fun onSendFinished(outcome: SendOutcome)
    }

    companion object {
        private const val TAG = "BleController"

        /** 扫描上限 15 秒 */
        private const val SCAN_TIMEOUT_MS = 15_000L

        /** 连接超时 10 秒 */
        private const val CONNECT_TIMEOUT_MS = 10_000L

        /** MTU 协商兜底等待时间：设备不回 onMtuChanged 时按默认 23 继续 */
        private const val MTU_TIMEOUT_MS = 2_000L

        /** 回执等待 3 秒 */
        private const val RECEIPT_TIMEOUT_MS = 3_000L

        /** 每包之间可选间隔，进一步降低失败率 */
        private const val PACKET_INTERVAL_MS = 20L

        /** 连接失败自动重试次数上限 */
        private const val MAX_RETRY = 2

        /** 重试前的等待时间 */
        private const val RETRY_DELAY_MS = 800L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothManager: BluetoothManager? =
        context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private var listener: Listener? = null

    var state: State = State.IDLE
        private set

    var mtu: Int = ProtocolConstants.DEFAULT_MTU
        private set

    private var gatt: BluetoothGatt? = null
    private var inboxChar: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null

    private var targetCode: String = ""
    private var targetAddress: String? = null
    private var targetName: String? = null

    /** 已经失败的尝试次数（不含首次） */
    private var failedAttempts: Int = 0
    private var pendingRetry: Boolean = false
    private var readySignaled: Boolean = false

    /** 两个就绪条件：CCCD 订阅完成 + MTU 协商结束 */
    private var cccdWritten: Boolean = false
    private var mtuSettled: Boolean = false

    // 发送上下文
    private var sendFrames: List<ByteArray> = emptyList()
    private var sendIndex: Int = 0
    private var receiptPending: Boolean = false

    // 各类超时任务
    private var scanTimeoutTask: Runnable? = null
    private var connectTimeoutTask: Runnable? = null
    private var mtuTimeoutTask: Runnable? = null
    private var receiptTimeoutTask: Runnable? = null

    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun isBleSupported(): Boolean = adapter != null

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    /** 判断是否真的处在可用连接状态（后台切回时用它识别"假已连接"） */
    fun isConnected(): Boolean {
        val g = gatt ?: return false
        if (adapter?.isEnabled != true) return false
        if (state != State.READY && state != State.SENDING) return false
        return g.device != null
    }

    // ================================================================
    //  扫描
    // ================================================================

    /** 扫码后：按配对码扫描广播 */
    fun startPairing(pairingCode: String) {
        dispatch {
            if (!isBluetoothEnabled()) {
                listener?.onBluetoothDisabled()
                return@dispatch
            }
            if (!isBleSupported()) {
                state = State.ERROR
                notifyState()
                listener?.onConnectFailed("本机不支持蓝牙低功耗（BLE）", false)
                return@dispatch
            }
            targetCode = PairingCodeParser.normalize(pairingCode)
            targetAddress = null
            targetName = null
            failedAttempts = 0
            pendingRetry = false
            startScan()
        }
    }

    /** 首页「最近连接设备」：跳过扫描，直接按地址连接 */
    fun connectDirectly(pairingCode: String, address: String) {
        dispatch {
            if (!isBluetoothEnabled()) {
                listener?.onBluetoothDisabled()
                return@dispatch
            }
            targetCode = PairingCodeParser.normalize(pairingCode)
            targetAddress = address
            targetName = null
            failedAttempts = 0
            pendingRetry = false
            connect()
        }
    }

    private fun startScan() {
        val a = adapter
        if (a == null || !a.isEnabled) {
            state = State.ERROR
            notifyState()
            listener?.onBluetoothDisabled()
            return
        }
        val scanner = a.bluetoothLeScanner
        if (scanner == null) {
            state = State.ERROR
            notifyState()
            listener?.onConnectFailed("蓝牙扫描不可用，请关闭再打开蓝牙后重试", false)
            return
        }

        closeGatt()
        state = State.SCANNING
        notifyState()

        cancelScanTimeout()
        val timeoutTask = Runnable {
            if (state == State.SCANNING) {
                stopScanInternal()
                state = State.ERROR
                notifyState()
                listener?.onScanTimeout()
            }
        }
        scanTimeoutTask = timeoutTask
        mainHandler.postDelayed(timeoutTask, SCAN_TIMEOUT_MS)

        // 设备端广播报文中并没有宣告 128 位服务 UUID（只带 FF FF + 4 字节 ASCII 配对码
        // 和广播名 XT-INPUT-<配对码>），用服务 UUID 做硬过滤会导致扫不到任何结果。
        // 这里改为不过滤扫描，配对码匹配完全交给 processScanResult。
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            scanner.startScan(null, settings, scanCallback)
        } catch (e: SecurityException) {
            Log.e(TAG, "startScan SecurityException", e)
            state = State.ERROR
            notifyState()
            listener?.onConnectFailed("缺少蓝牙扫描权限，请到系统设置中授权", false)
        }
    }

    private fun stopScanInternal() {
        cancelScanTimeout()
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan failed", e)
        }
    }

    private fun cancelScanTimeout() {
        scanTimeoutTask?.let { mainHandler.removeCallbacks(it) }
        scanTimeoutTask = null
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result?.let { dispatch { processScanResult(it) } }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>?) {
            results?.forEach { item -> dispatch { processScanResult(item) } }
        }

        override fun onScanFailed(errorCode: Int) {
            dispatch {
                if (state == State.SCANNING) {
                    stopScanInternal()
                    state = State.ERROR
                    notifyState()
                    listener?.onConnectFailed("扫描失败（错误码 $errorCode），请重试", false)
                }
            }
        }
    }

    /**
     * 从扫描结果里挑出配对码匹配的那一台。
     * 优先比对 manufacturer_data（FF FF + 4 字节 ASCII 配对码），广播名只作兜底；
     * 这样附近有多台同类设备时也不会连错。
     */
    private fun processScanResult(result: ScanResult) {
        if (state != State.SCANNING) return
        val code = targetCode
        if (code.isEmpty()) return
        val device = result.device ?: return

        val record = result.scanRecord
        val manufacturerCode = extractManufacturerPairingCode(record)
        val name = record?.deviceName?.takeIf { it.isNotBlank() } ?: safeDeviceName(device)
        val nameMatches = name?.uppercase()?.endsWith(code) == true

        val matched = when {
            manufacturerCode != null -> manufacturerCode == code
            else -> nameMatches
        }
        if (!matched) return

        stopScanInternal()
        targetAddress = device.address
        targetName = name
        listener?.onDeviceResolved(device.address, name)
        connect()
    }

    private fun extractManufacturerPairingCode(record: ScanRecord?): String? {
        if (record == null) return null
        // 标准读法：company id 0xFFFF 之后就是 4 字节 ASCII 配对码
        val data = record.getManufacturerSpecificData(ProtocolConstants.COMPANY_ID)
        if (data != null && data.size >= 4) {
            val code = String(data, 0, 4, Charsets.US_ASCII)
            if (PairingCodeParser.isValidCode(code)) return code.uppercase()
        }
        // 兜底：直接解析原始广播字节，兼容部分厂商把 company id 剥离的情况
        val raw = record.bytes ?: return null
        var index = 0
        while (index + 1 < raw.size) {
            val length = raw[index].toInt() and 0xFF
            if (length == 0) break
            val next = index + 1 + length
            if (next > raw.size) break
            val type = raw[index + 1].toInt() and 0xFF
            if (type == 0xFF && length >= 5) {
                // 跳过 1 字节长度 + 1 字节类型 + 2 字节 company id
                val start = index + 4
                if (start + 4 <= raw.size) {
                    val code = String(raw, start, 4, Charsets.US_ASCII)
                    if (PairingCodeParser.isValidCode(code)) return code.uppercase()
                }
            }
            index = next
        }
        return null
    }

    private fun safeDeviceName(device: BluetoothDevice): String? = try {
        device.name
    } catch (e: SecurityException) {
        null
    }

    // ================================================================
    //  连接
    // ================================================================

    private fun connect() {
        val address = targetAddress
        if (address.isNullOrEmpty()) {
            state = State.ERROR
            notifyState()
            listener?.onConnectFailed("没有可连接的设备地址", false)
            return
        }
        val a = adapter
        if (a == null || !a.isEnabled) {
            state = State.ERROR
            notifyState()
            listener?.onBluetoothDisabled()
            return
        }
        val device = try {
            a.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            null
        }
        if (device == null) {
            state = State.ERROR
            notifyState()
            listener?.onConnectFailed("设备地址无效，请重新扫码", false)
            return
        }

        closeGatt()
        state = State.CONNECTING
        notifyState()

        readySignaled = false
        cccdWritten = false
        mtuSettled = false
        mtu = ProtocolConstants.DEFAULT_MTU

        cancelConnectTimeout()
        val timeoutTask = Runnable {
            if (state == State.CONNECTING || state == State.DISCOVERING) {
                handleAttemptFailure("连接超时")
            }
        }
        connectTimeoutTask = timeoutTask
        mainHandler.postDelayed(timeoutTask, CONNECT_TIMEOUT_MS)

        // autoConnect 必须为 false：系统自动重连语义不可控
        gatt = try {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            Log.e(TAG, "connectGatt failed", e)
            null
        }
        if (gatt == null) {
            handleAttemptFailure("无法发起连接")
        }
    }

    private fun cancelConnectTimeout() {
        connectTimeoutTask?.let { mainHandler.removeCallbacks(it) }
        connectTimeoutTask = null
    }

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            // 注意：所有 GATT 回调都在 Binder 线程，必须切主线程再动状态
            dispatch {
                if (g !== gatt) {
                    // 旧连接的回调，直接关掉，避免泄漏
                    runCatching { g.close() }
                    return@dispatch
                }
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    cancelConnectTimeout()
                    state = State.DISCOVERING
                    notifyState()
                    if (!g.discoverServices()) {
                        handleAttemptFailure("服务发现失败")
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    handleLinkLost(status)
                } else if (status != BluetoothGatt.GATT_SUCCESS) {
                    handleLinkLost(status)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            dispatch {
                if (g !== gatt) return@dispatch
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    handleAttemptFailure("服务发现失败（$status）")
                    return@dispatch
                }
                // 诊断用：打印设备实际暴露的服务与特征 UUID，真机上按 logcat 过滤
                // tag = BleController 即可核对固件与 APK 的 UUID 是否一致
                Log.i(TAG, "onServicesDiscovered: 共发现 ${g.services?.size ?: 0} 个服务")
                g.services?.forEach { discoveredService ->
                    Log.i(TAG, "  service: ${discoveredService.uuid}")
                    discoveredService.characteristics?.forEach { characteristic ->
                        Log.i(
                            TAG,
                            "    char: ${characteristic.uuid} properties=0x${
                                characteristic.properties.toString(16)
                            }"
                        )
                    }
                }

                val service = g.getService(BleUuids.SERVICE)
                val inbox = service?.getCharacteristic(BleUuids.INBOX)
                val statusCharacteristic = service?.getCharacteristic(BleUuids.STATUS)
                if (service == null || inbox == null || statusCharacteristic == null) {
                    // 缺任何一个特征都直接断开（设备固件版本不匹配）
                    closeGatt()
                    pendingRetry = false
                    state = State.ERROR
                    notifyState()
                    listener?.onConnectFailed("设备固件版本不匹配（缺少必要服务或特征）", false)
                    return@dispatch
                }
                inboxChar = inbox
                statusChar = statusCharacteristic

                // 第一步：本地开启通知开关
                if (!g.setCharacteristicNotification(statusCharacteristic, true)) {
                    handleAttemptFailure("订阅通知失败")
                    return@dispatch
                }
                // 第二步（关键）：必须手动往 CCCD（0x2902）写入 0x01 0x00，
                // 否则设备侧的 notify 不会被开启，手机永远收不到 OK/TOO_LONG 回执。
                val cccd = statusCharacteristic.getDescriptor(BleUuids.CCCD)
                if (cccd == null) {
                    handleAttemptFailure("设备缺少 CCCD 描述符，无法订阅回执")
                    return@dispatch
                }
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (!g.writeDescriptor(cccd)) {
                    handleAttemptFailure("写入 CCCD 失败")
                }
            }
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            dispatch {
                if (g !== gatt) return@dispatch
                if (descriptor.uuid != BleUuids.CCCD) return@dispatch
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    handleAttemptFailure("订阅通知失败（$status）")
                    return@dispatch
                }
                cccdWritten = true
                // 订阅成功后请求 MTU，用回调里的实际值计算包体
                requestMtuSafely()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtuValue: Int, status: Int) {
            dispatch {
                if (g !== gatt) return@dispatch
                cancelMtuTimeout()
                mtu = if (status == BluetoothGatt.GATT_SUCCESS && mtuValue >= BleFrameCodec.MIN_MTU) {
                    mtuValue
                } else {
                    ProtocolConstants.DEFAULT_MTU
                }
                mtuSettled = true
                markReadyIfPossible()
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            dispatch {
                if (g !== gatt) return@dispatch
                if (characteristic.uuid != BleUuids.INBOX) return@dispatch
                if (state != State.SENDING) return@dispatch
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    abortSend("写入失败（$status），连接已断开，请重新扫码")
                    return@dispatch
                }
                // 只有收到 onCharacteristicWrite 回调后才允许发下一包，
                // 绝对不能在上一次 writeCharacteristic 未回调时连续再写。
                sendIndex += 1
                listener?.onSendProgress(sendIndex, sendFrames.size)
                if (sendIndex >= sendFrames.size) {
                    // 全部包写完，进入等待回执阶段
                    startReceiptTimeout()
                } else {
                    mainHandler.postDelayed({
                        if (state == State.SENDING) writeNextFrame()
                    }, PACKET_INTERVAL_MS)
                }
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            val value = characteristic.value?.copyOf()
            val uuid = characteristic.uuid
            dispatch {
                if (g !== gatt) return@dispatch
                if (uuid != BleUuids.STATUS) return@dispatch
                onReceipt(BleFrameCodec.decodeReceipt(value))
            }
        }
    }

    private fun requestMtuSafely() {
        val g = gatt ?: return
        mtuSettled = false
        val requested = try {
            g.requestMtu(ProtocolConstants.TARGET_MTU)
        } catch (e: Exception) {
            Log.w(TAG, "requestMtu failed", e)
            false
        }
        if (!requested) {
            // 有些设备不支持 MTU 协商：退回 BLE 默认值继续
            mtu = ProtocolConstants.DEFAULT_MTU
            mtuSettled = true
            markReadyIfPossible()
            return
        }
        cancelMtuTimeout()
        val task = Runnable {
            if (!mtuSettled) {
                // 兜底：设备没回 onMtuChanged 时按默认 MTU 继续，
                // 正常路径仍然使用回调里协商成功的实际值。
                mtu = ProtocolConstants.DEFAULT_MTU
                mtuSettled = true
                markReadyIfPossible()
            }
        }
        mtuTimeoutTask = task
        mainHandler.postDelayed(task, MTU_TIMEOUT_MS)
    }

    private fun cancelMtuTimeout() {
        mtuTimeoutTask?.let { mainHandler.removeCallbacks(it) }
        mtuTimeoutTask = null
    }

    /** CCCD 订阅 + MTU 协商都完成后才允许发数据 */
    private fun markReadyIfPossible() {
        if (!cccdWritten || !mtuSettled) return
        if (readySignaled) return
        readySignaled = true
        cancelConnectTimeout()
        state = State.READY
        failedAttempts = 0
        notifyState()
        val g = gatt ?: return
        val address = g.device?.address.orEmpty()
        listener?.onReady(mtu, address, targetName)
    }

    private fun handleLinkLost(gattStatus: Int) {
        val previous = state
        cancelConnectTimeout()
        cancelMtuTimeout()
        closeGatt()
        when (previous) {
            State.READY, State.SENDING -> {
                state = State.ERROR
                notifyState()
                if (previous == State.SENDING) {
                    finishSend(SendOutcome.Disconnected)
                }
                listener?.onDisconnected("连接已断开，请重新扫码")
            }
            State.CONNECTING, State.DISCOVERING -> {
                val reason = if (gattStatus == 133) "连接失败（GATT 133）" else "连接中断（$gattStatus）"
                handleAttemptFailure(reason)
            }
            else -> {
                state = State.ERROR
                notifyState()
            }
        }
    }

    /** 连接失败：最多自动重试 2 次，仍失败则抛给界面 */
    private fun handleAttemptFailure(reason: String) {
        cancelConnectTimeout()
        cancelMtuTimeout()
        closeGatt()
        if (failedAttempts < MAX_RETRY) {
            failedAttempts += 1
            pendingRetry = true
            state = State.CONNECTING
            notifyState()
            listener?.onConnectFailed(reason, true)
            mainHandler.postDelayed({
                if (pendingRetry) {
                    pendingRetry = false
                    connect()
                }
            }, RETRY_DELAY_MS)
        } else {
            pendingRetry = false
            state = State.ERROR
            notifyState()
            listener?.onConnectFailed(reason, false)
        }
    }

    // ================================================================
    //  发送
    // ================================================================

    fun sendText(text: String) {
        dispatch {
            if (state == State.SENDING) return@dispatch // 防重复点击 / 防重入
            if (state != State.READY) {
                listener?.onSendFinished(SendOutcome.Disconnected)
                return@dispatch
            }
            if (gatt == null || inboxChar == null) {
                listener?.onSendFinished(SendOutcome.Disconnected)
                return@dispatch
            }
            when (val result = BleFrameCodec.encode(text, mtu)) {
                is BleFrameCodec.EncodeResult.Failure -> {
                    val outcome = when (result.reason) {
                        BleFrameCodec.FailureReason.TOO_LONG -> SendOutcome.TooLong
                        BleFrameCodec.FailureReason.EMPTY_TEXT -> SendOutcome.Failed(result.message)
                        BleFrameCodec.FailureReason.INVALID_MTU -> SendOutcome.Failed(result.message)
                    }
                    listener?.onSendFinished(outcome)
                }
                is BleFrameCodec.EncodeResult.Success -> {
                    sendFrames = result.frames
                    sendIndex = 0
                    receiptPending = true
                    state = State.SENDING
                    notifyState()
                    listener?.onSendProgress(0, sendFrames.size)
                    writeNextFrame()
                }
            }
        }
    }

    private fun writeNextFrame() {
        val g = gatt
        val ch = inboxChar
        if (g == null || ch == null) {
            abortSend("连接已断开，请重新扫码")
            return
        }
        if (sendIndex >= sendFrames.size) {
            startReceiptTimeout()
            return
        }
        val frame = sendFrames[sendIndex]
        // WRITE_TYPE_DEFAULT = 带响应写入，可靠性更高
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        ch.value = frame
        val started = try {
            g.writeCharacteristic(ch)
        } catch (e: Exception) {
            Log.e(TAG, "writeCharacteristic failed", e)
            false
        }
        if (!started) {
            // 中途失败：切错误状态，绝不继续发剩余包
            abortSend("发送失败，连接已断开，请重新扫码")
        }
    }

    private fun startReceiptTimeout() {
        cancelReceiptTimeout()
        val task = Runnable {
            if (state == State.SENDING) {
                state = State.READY
                notifyState()
                finishSend(SendOutcome.NoAck)
            }
        }
        receiptTimeoutTask = task
        mainHandler.postDelayed(task, RECEIPT_TIMEOUT_MS)
    }

    private fun cancelReceiptTimeout() {
        receiptTimeoutTask?.let { mainHandler.removeCallbacks(it) }
        receiptTimeoutTask = null
    }

    private fun onReceipt(receipt: BleFrameCodec.Receipt) {
        // 只有正在等回执时才算数，避免无关 notify 影响界面
        if (!receiptPending || state != State.SENDING) return
        receiptPending = false
        cancelReceiptTimeout()
        state = State.READY
        notifyState()
        val outcome = when (receipt) {
            BleFrameCodec.Receipt.OK -> SendOutcome.Ok
            BleFrameCodec.Receipt.TOO_LONG -> SendOutcome.TooLong
            BleFrameCodec.Receipt.BAD_FRAME -> SendOutcome.BadFrame
            BleFrameCodec.Receipt.UNKNOWN -> SendOutcome.UnknownReceipt
        }
        finishSend(outcome)
    }

    private fun finishSend(outcome: SendOutcome) {
        receiptPending = false
        sendFrames = emptyList()
        sendIndex = 0
        listener?.onSendFinished(outcome)
    }

    private fun abortSend(reason: String) {
        cancelReceiptTimeout()
        closeGatt()
        state = State.ERROR
        notifyState()
        finishSend(SendOutcome.Disconnected)
        listener?.onDisconnected(reason)
    }

    // ================================================================
    //  断开 / 生命周期
    // ================================================================

    fun disconnect() {
        dispatch {
            pendingRetry = false
            cancelScanTimeout()
            cancelConnectTimeout()
            cancelMtuTimeout()
            cancelReceiptTimeout()
            receiptPending = false
            stopScanInternal()
            closeGatt()
            state = State.IDLE
            readySignaled = false
            targetAddress = null
            notifyState()
        }
    }

    /** 系统蓝牙被用户关闭时调用：静默清理，界面提示由上层统一处理 */
    fun handleBluetoothDisabled() {
        dispatch {
            pendingRetry = false
            cancelScanTimeout()
            cancelConnectTimeout()
            cancelMtuTimeout()
            cancelReceiptTimeout()
            receiptPending = false
            stopScanInternal()
            closeGatt()
            state = State.IDLE
            readySignaled = false
            notifyState()
        }
    }

    /**
     * 从后台回到前台时校验连接是否真实存在。
     * 返回 true 表示确实还连着；返回 false 表示之前的"已连接"已经失效。
     */
    fun checkLinkOnResume(): Boolean {
        val connected = isConnected()
        if (!connected && (state == State.READY || state == State.SENDING)) {
            dispatch {
                cancelReceiptTimeout()
                closeGatt()
                receiptPending = false
                state = State.ERROR
                notifyState()
            }
        }
        return connected
    }

    fun release() {
        listener = null
        dispatch {
            pendingRetry = false
            cancelScanTimeout()
            cancelConnectTimeout()
            cancelMtuTimeout()
            cancelReceiptTimeout()
            stopScanInternal()
            closeGatt()
            state = State.IDLE
        }
    }

    /** 统一关闭 GATT：任何异常路径都必须走到这里，避免连接泄漏 */
    private fun closeGatt() {
        val g = gatt
        gatt = null
        inboxChar = null
        statusChar = null
        readySignaled = false
        cccdWritten = false
        mtuSettled = false
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
            Log.d(TAG, "gatt closed")
        }
    }

    private fun notifyState() {
        val current = state
        listener?.onStateChanged(current)
    }

    /** 把回调统一切到主线程（主线程直接执行，避免多余延迟） */
    private fun dispatch(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }
}
