package com.mrwmrfox.inkscreeninput

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.mrwmrfox.inkscreeninput.ui.AppRoot
import com.mrwmrfox.inkscreeninput.ui.theme.InkScreenInputTheme

/**
 * 唯一的 Activity，四个页面全部用 Compose 在这个 Activity 内切换。
 *
 * 系统栏采用 Android 原生的 edge-to-edge 沉浸式方案：
 *   enableEdgeToEdge() 让内容延伸到状态栏 / 导航栏之下，状态栏图标深浅由系统栏样式自动适配，
 *   页面内部再由 Material 3 的 Scaffold + TopAppBar 统一消费 WindowInsets，避免内容被系统栏遮挡。
 *
 * 这里额外做两件事：
 *   1. 监听系统蓝牙开关的广播（任何变化都要给用户可见提示，不能静默失败）；
 *   2. onResume 时校验连接真实性，避免从后台切回来显示假的「已连接」。
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private var receiverRegistered = false

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> viewModel.onBluetoothAdapterStateChanged(true)
                BluetoothAdapter.STATE_OFF -> viewModel.onBluetoothAdapterStateChanged(false)
                else -> Unit
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            InkScreenInputTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppRoot(viewModel = viewModel)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            val registered = runCatching {
                ContextCompat.registerReceiver(
                    this,
                    bluetoothStateReceiver,
                    IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }.isSuccess
            receiverRegistered = registered
        }
    }

    override fun onStop() {
        super.onStop()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(bluetoothStateReceiver) }
            receiverRegistered = false
        }
    }

    override fun onResume() {
        super.onResume()
        // 回到前台：核对连接是否还真实存在（进后台不断开，但系统断开要正确处理）
        viewModel.onAppResumed()
    }
}
