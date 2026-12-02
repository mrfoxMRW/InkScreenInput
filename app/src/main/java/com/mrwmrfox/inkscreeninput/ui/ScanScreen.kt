package com.mrwmrfox.inkscreeninput.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.ResultPoint
import com.mrwmrfox.inkscreeninput.R
import com.mrwmrfox.inkscreeninput.model.PairingCodeParser
import com.mrwmrfox.inkscreeninput.model.QrParseResult
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.CompoundBarcodeView

/**
 * 扫码页：Material 3 结构 —— Scaffold + CenterAlignedTopAppBar（返回 / 手电筒），
 * 取景区域用 AndroidView 包裹已有的 ZXing CompoundBarcodeView（相机预览只能靠原生 View）。
 *
 * 行为要求：扫到非 XTINPUT 格式的码时，提示「不是本应用的配对码」，并继续停留在本页扫码，
 * 不让用户退出后重新进入，所以这里用的是「识别一次 → 校验 → 不合格则重新开扫」的方式。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(onValidCode: (String) -> Unit, onCancel: () -> Unit) {
    val barcodeViewState = remember { mutableStateOf<CompoundBarcodeView?>(null) }
    val torchState = remember { mutableStateOf(false) }
    val tipState = remember { mutableStateOf<String?>(null) }
    // 已经拿到合法配对码后不再重复回调，避免同一张码触发多次跳转
    val resolvedState = remember { mutableStateOf(false) }
    val handler = remember { Handler(Looper.getMainLooper()) }

    // 开启一次单次解码；回调里校验格式，不合格则延时重新开启
    fun arm(view: CompoundBarcodeView) {
        if (resolvedState.value) return
        view.resume()
        view.barcodeView.decodeSingle(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult?) {
                val raw = result?.text
                if (resolvedState.value || raw.isNullOrBlank()) return
                when (val parsed = PairingCodeParser.parse(raw)) {
                    is QrParseResult.Success -> {
                        resolvedState.value = true
                        onValidCode(parsed.pairingCode)
                    }

                    is QrParseResult.Invalid -> {
                        tipState.value = parsed.message
                        handler.postDelayed({
                            val current = barcodeViewState.value
                            if (!resolvedState.value && current != null && current.isAttachedToWindow) {
                                arm(current)
                            }
                        }, 1000L)
                    }
                }
            }

            override fun possibleResultPoints(resultPoints: List<ResultPoint>?) = Unit
        })
    }

    // 相机随页面可见性暂停 / 恢复，避免退到后台还占着摄像头
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> barcodeViewState.value?.resume()
                Lifecycle.Event.ON_PAUSE -> barcodeViewState.value?.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            barcodeViewState.value?.pause()
            handler.removeCallbacksAndMessages(null)
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("扫描二维码") },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            barcodeViewState.value?.pause()
                            onCancel()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val view = barcodeViewState.value ?: return@IconButton
                            torchState.value = !torchState.value
                            if (torchState.value) view.setTorchOn() else view.setTorchOff()
                        }
                    ) {
                        Icon(
                            painter = painterResource(
                                id = if (torchState.value) R.drawable.ic_flash_on else R.drawable.ic_flash_off
                            ),
                            contentDescription = if (torchState.value) "关闭手电筒" else "打开手电筒"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp)
                    .background(Color.Black, RoundedCornerShape(16.dp))
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val view = CompoundBarcodeView(ctx)
                        barcodeViewState.value = view
                        // 等视图挂载完成后再开相机，避免 Surface 还没就绪就被调用
                        view.post { arm(view) }
                        view
                    }
                )

                tipState.value?.let { message ->
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Text(
                            text = message,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            Text(
                text = "把墨水屏上的配对二维码放进取景框，识别成功后会自动开始连接",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            )
        }
    }
}
