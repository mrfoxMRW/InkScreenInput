package com.mrwmrfox.inkscreeninput.model

import java.util.UUID

/**
 * 设备侧固定的 GATT 标识，不可修改。
 */
object BleUuids {
    val SERVICE: UUID = UUID.fromString("f3a2c001-0000-4000-8000-000000000001")
    val INBOX: UUID = UUID.fromString("f3a2c002-0000-4000-8000-000000000002")
    val STATUS: UUID = UUID.fromString("f3a2c003-0000-4000-8000-000000000003")

    /** Client Characteristic Configuration Descriptor，订阅 notify 必须写它 */
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}

object ProtocolConstants {
    const val QR_PREFIX = "XTINPUT"
    const val QR_VERSION = "1"
    const val NAME_PREFIX = "XT-INPUT-"
    const val COMPANY_ID = 0xFFFF
    const val TARGET_MTU = 247
    const val DEFAULT_MTU = 23
    const val MAX_TOTAL_BYTES = 256
}

/** 二维码解析结果 */
sealed class QrParseResult {
    data class Success(val pairingCode: String) : QrParseResult()
    data class Invalid(val message: String) : QrParseResult()
}

/**
 * 二维码格式：XTINPUT:1:<4 位配对码>，例如 XTINPUT:1:A7F3
 * - 前缀不是 XTINPUT：不是本应用的配对码
 * - 版本不是 1：APK 版本过旧
 * - 配对码必须正好 4 位十六进制字符
 */
object PairingCodeParser {

    private val HEX4 = Regex("^[0-9A-Fa-f]{4}$")

    fun parse(raw: String?): QrParseResult {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return QrParseResult.Invalid("二维码内容为空")
        val parts = text.split(":")
        if (parts.size != 3) return QrParseResult.Invalid("不是本应用的配对码")
        if (parts[0] != ProtocolConstants.QR_PREFIX) return QrParseResult.Invalid("不是本应用的配对码")
        if (parts[1] != ProtocolConstants.QR_VERSION) return QrParseResult.Invalid("APK 版本过旧，请更新")
        val code = parts[2].trim()
        if (!isValidCode(code)) return QrParseResult.Invalid("配对码格式不正确（应为 4 位十六进制）")
        return QrParseResult.Success(code.uppercase())
    }

    fun isValidCode(code: String?): Boolean = code != null && HEX4.matches(code)

    fun normalize(code: String?): String = code?.trim()?.uppercase().orEmpty()
}
