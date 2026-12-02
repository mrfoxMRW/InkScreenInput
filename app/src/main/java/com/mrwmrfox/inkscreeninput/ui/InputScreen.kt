package com.mrwmrfox.inkscreeninput.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mrwmrfox.inkscreeninput.ble.BleFrameCodec
import kotlinx.coroutines.delay

/**
 * 输入页（Material 3）：
 * - TopAppBar 显示标题与「断开」动作
 * - Card 显示连接状态 + 配对码 + 当前 MTU（每包可用字节由 (MTU-3)-2 算出）
 * - 至少 6 行高度的 OutlinedTextField，自动聚焦并弹出软键盘
 * - 实时显示字节数 / 字数，超过 256 字节时字节数变红、发送按钮禁用，并提示超出多少字节
 * - 发送中用 LinearProgressIndicator 显示「正在发送 x/y 包」，结束后用 Card 展示结果
 * - 发送成功后保留文本，只把光标移到末尾，方便连续追加发送
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InputScreen(
    pairingCode: String,
    mtu: Int,
    sendState: SendUiState,
    onSend: (String) -> Unit,
    onDisconnect: () -> Unit
) {
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    val byteCount = remember(value.text) { BleFrameCodec.utf8ByteCount(value.text) }
    val bodySize = remember(mtu) { BleFrameCodec.bodySize(mtu) }
    val packetCount = if (bodySize > 0 && byteCount > 0) (byteCount + bodySize - 1) / bodySize else 0
    val sending = sendState is SendUiState.Sending
    val tooLong = byteCount > BleFrameCodec.MAX_TOTAL_BYTES
    val overflow = byteCount - BleFrameCodec.MAX_TOTAL_BYTES

    // 自动获得焦点并弹出软键盘，省掉用户先点一下输入框的步骤
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        delay(200)
        keyboard?.show()
    }

    // 发送成功后保留文本，光标移到末尾，方便用户继续追加
    LaunchedEffect(sendState) {
        val current = sendState
        if (current is SendUiState.Result && current.success) {
            value = value.copy(selection = TextRange(value.text.length))
            focusRequester.requestFocus()
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("输入文字") },
                actions = {
                    TextButton(onClick = onDisconnect) { Text("断开") }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // 连接状态卡片
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "已连接",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "配对码 $pairingCode",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "MTU $mtu · 每包最多 $bodySize 字节（(MTU-3)-2）· 单条上限 ${BleFrameCodec.MAX_TOTAL_BYTES} 字节",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp)
                    .focusRequester(focusRequester),
                placeholder = { Text("在这里输入要发送到墨水屏的文字…") },
                textStyle = MaterialTheme.typography.bodyLarge,
                enabled = !sending,
                maxLines = 12,
                shape = MaterialTheme.shapes.medium
            )

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$byteCount / ${BleFrameCodec.MAX_TOTAL_BYTES} 字节",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (tooLong) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (tooLong) FontWeight.Bold else FontWeight.Normal
                )
                Text(
                    text = "字数 ${value.text.length} · 约 $packetCount 包",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (tooLong) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "超出 $overflow 字节，请删减后再发送（设备单条上限 ${BleFrameCodec.MAX_TOTAL_BYTES} 字节）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(Modifier.height(12.dp))

            Button(
                onClick = {
                    keyboard?.hide()
                    onSend(value.text)
                },
                enabled = !sending && value.text.isNotBlank() && !tooLong,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text(text = if (sending) "正在发送…" else "发送", fontSize = 17.sp)
            }

            val current = sendState
            if (current is SendUiState.Sending) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "正在发送 ${current.sent}/${current.total} 包",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = {
                        if (current.total > 0) current.sent.toFloat() / current.total else 0f
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(MaterialTheme.shapes.small)
                )
            }

            if (current is SendUiState.Result) {
                Spacer(Modifier.height(12.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (current.success) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        }
                    )
                ) {
                    Text(
                        text = current.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (current.success) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                }
            }
        }
    }
}
