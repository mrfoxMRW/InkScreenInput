package com.mrwmrfox.inkscreeninput.ble

/**
 * BLE 分包 / 解包工具（与 UI、GATT 完全解耦，便于复用到其他设备）。
 *
 * 帧格式（每一包 = 一次 GATT 写入）：
 *   字节 0      : seq 序号，从 0x00 开始，每包 +1，超过 255 回绕到 0
 *   字节 1      : flag 标志，0x00 = 后面还有包，0x01 = 这是最后一包
 *   字节 2..N   : 这段文本的 UTF-8 原始字节
 *
 * 单包 body 长度 = (MTU - 3) - 2：
 *   MTU - 3 是一次 GATT 写入能承载的 ATT payload 上限（3 字节 ATT 头），
 *   再减去 2 字节帧头，才是真正可用的文本字节数。
 *   例如默认 MTU 23 → payload 20 → body 18 字节。
 *
 * 切分规则：直接按字节切，不回避切开多字节字符。
 * 设备端会把一条消息的所有字节拼完再整体做 UTF-8 解码，
 * 因此把一个汉字的 3 个字节或一个 emoji 的 4 个字节分到两包里也不会乱码。
 */
object BleFrameCodec {

    /** 设备侧硬限制：一条消息总字节数不得超过 256 字节 */
    const val MAX_TOTAL_BYTES = 256

    /** BLE 默认 MTU（未协商成功时的安全值） */
    const val DEFAULT_MTU = 23

    /** ATT 规定的最小 MTU */
    const val MIN_MTU = 23

    /** 帧头长度：1 字节 seq + 1 字节 flag */
    const val HEADER_SIZE = 2

    const val FLAG_MORE = 0x00
    const val FLAG_LAST = 0x01

    enum class FailureReason { EMPTY_TEXT, TOO_LONG, INVALID_MTU }

    /** 编码结果：成功返回分包列表，失败返回明确原因（便于界面提示） */
    sealed class EncodeResult {
        data class Success(
            val frames: List<ByteArray>,
            val totalBytes: Int,
            val bodySize: Int,
            val mtu: Int
        ) : EncodeResult()

        data class Failure(
            val reason: FailureReason,
            val totalBytes: Int,
            val maxBytes: Int,
            val overflowBytes: Int,
            val message: String
        ) : EncodeResult()
    }

    /** 设备回执 */
    enum class Receipt { OK, TOO_LONG, BAD_FRAME, UNKNOWN }

    /** (MTU - 3)：一次写入可承载的 ATT payload 上限 */
    fun payloadSize(mtu: Int): Int = if (mtu < MIN_MTU) 0 else mtu - 3

    /** 单包可用的文本字节数 = (MTU - 3) - 2 */
    fun bodySize(mtu: Int): Int {
        val payload = payloadSize(mtu)
        return if (payload <= HEADER_SIZE) 0 else payload - HEADER_SIZE
    }

    /** 文本的 UTF-8 字节数（emoji 为 4 字节，汉字 3 字节） */
    fun utf8ByteCount(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    /**
     * 把一条文本编码为若干帧。
     * @param text 要发送的原文
     * @param mtu  onMtuChanged 回调里拿到的实际协商 MTU（不要假定 23 或 247）
     */
    fun encode(text: String, mtu: Int): EncodeResult {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) {
            return EncodeResult.Failure(
                reason = FailureReason.EMPTY_TEXT,
                totalBytes = 0,
                maxBytes = MAX_TOTAL_BYTES,
                overflowBytes = 0,
                message = "请输入要发送的文字"
            )
        }
        val body = bodySize(mtu)
        if (body <= 0) {
            return EncodeResult.Failure(
                reason = FailureReason.INVALID_MTU,
                totalBytes = bytes.size,
                maxBytes = MAX_TOTAL_BYTES,
                overflowBytes = 0,
                message = "蓝牙 MTU 异常（$mtu），请断开连接后重试"
            )
        }
        if (bytes.size > MAX_TOTAL_BYTES) {
            val overflow = bytes.size - MAX_TOTAL_BYTES
            return EncodeResult.Failure(
                reason = FailureReason.TOO_LONG,
                totalBytes = bytes.size,
                maxBytes = MAX_TOTAL_BYTES,
                overflowBytes = overflow,
                message = "文字共 ${bytes.size} 字节，超出上限 $overflow 字节"
            )
        }

        val frames = ArrayList<ByteArray>(bytes.size / body + 1)
        var offset = 0
        var seq = 0
        while (offset < bytes.size) {
            val chunk = minOf(body, bytes.size - offset)
            val end = offset + chunk
            val frame = ByteArray(chunk + HEADER_SIZE)
            frame[0] = (seq and 0xFF).toByte()
            frame[1] = if (end >= bytes.size) FLAG_LAST.toByte() else FLAG_MORE.toByte()
            System.arraycopy(bytes, offset, frame, HEADER_SIZE, chunk)
            frames.add(frame)
            offset = end
            seq = (seq + 1) and 0xFF
        }
        return EncodeResult.Success(frames = frames, totalBytes = bytes.size, bodySize = body, mtu = mtu)
    }

    /** 解析设备回执（STATUS 特征 notify 上来的 UTF-8 ASCII 字符串） */
    fun decodeReceipt(raw: ByteArray?): Receipt {
        if (raw == null || raw.isEmpty()) return Receipt.UNKNOWN
        return when (String(raw, Charsets.UTF_8).trim().uppercase()) {
            "OK" -> Receipt.OK
            "TOO_LONG" -> Receipt.TOO_LONG
            "BAD_FRAME" -> Receipt.BAD_FRAME
            else -> Receipt.UNKNOWN
        }
    }

    /** 调试用：把一帧的头部信息打印成可读文本 */
    fun describe(frames: List<ByteArray>): String = frames.mapIndexed { index, frame ->
        val seq = frame[0].toInt() and 0xFF
        val flag = frame[1].toInt() and 0xFF
        "#$index seq=$seq flag=$flag body=${frame.size - HEADER_SIZE}"
    }.joinToString("\n")
}
