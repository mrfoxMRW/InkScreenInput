package com.mrwmrfox.inkscreeninput.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.mrwmrfox.inkscreeninput.MainViewModel

/**
 * 页面容器：根据状态机所在的页面切换四个 Composable，并统一处理一次性提示（Snackbar）。
 *
 * 系统栏内边距不在这里消费：每个页面都有自己的 Scaffold + CenterAlignedTopAppBar，
 * 由各自的 Scaffold 处理状态栏 / 导航栏 insets，这里只负责浮层提示（Snackbar）。
 */
@Composable
fun AppRoot(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val message = state.message

    LaunchedEffect(message?.id) {
        val current = message ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = current.text,
            actionLabel = current.actionLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Long
        )
        if (result == SnackbarResult.ActionPerformed) {
            when (current.action) {
                MessageAction.BLUETOOTH_SETTINGS -> openBluetoothSettings(context)
                MessageAction.APP_SETTINGS -> openAppSettings(context)
                MessageAction.LOCATION_SETTINGS -> openLocationSettings(context)
                null -> Unit
            }
        }
        viewModel.consumeMessage(current.id)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.navigationBarsPadding()
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (state.screen) {
                Screen.HOME -> HomeScreen(state = state, viewModel = viewModel)

                Screen.SCAN -> ScanScreen(
                    onValidCode = viewModel::onQrCodeScanned,
                    onCancel = viewModel::backToHome
                )

                Screen.CONNECT -> ConnectScreen(
                    pairingCode = state.pairingCode,
                    phaseLabel = state.phaseLabel,
                    hint = state.connectHint,
                    timedOut = state.scanTimedOut,
                    onRetry = viewModel::retryConnect,
                    onCancel = viewModel::cancelConnect
                )

                Screen.INPUT -> InputScreen(
                    pairingCode = state.pairingCode,
                    mtu = state.mtu,
                    sendState = state.sendState,
                    onSend = viewModel::sendText,
                    onDisconnect = viewModel::disconnect
                )

                Screen.ABOUT -> AboutScreen(onBack = viewModel::backToHome)
            }
        }
    }
}

/** 跳系统蓝牙设置 */
fun openBluetoothSettings(context: Context) {
    val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

/** 跳本应用详情页（用于手动授予被拒绝的权限） */
fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** 跳系统定位服务开关（Android 11 及以下 BLE 扫描依赖它） */
fun openLocationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
