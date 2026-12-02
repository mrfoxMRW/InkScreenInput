package com.mrwmrfox.inkscreeninput.ui

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mrwmrfox.inkscreeninput.BuildConfig
import com.mrwmrfox.inkscreeninput.MainViewModel
import com.mrwmrfox.inkscreeninput.data.RecentDevice
import com.mrwmrfox.inkscreeninput.util.PermissionUtils

/** 进入扫码前的准备状态：蓝牙权限 / 旧系统的定位服务开关 */
private enum class ScanReadiness { READY, NO_BLE_PERMISSION, NO_LOCATION_SERVICE }

private fun checkScanReadiness(context: Context): ScanReadiness = when {
    !PermissionUtils.hasBlePermissions(context) -> ScanReadiness.NO_BLE_PERMISSION
    PermissionUtils.needsLocationForScan() && !PermissionUtils.isLocationServiceEnabled(context) ->
        ScanReadiness.NO_LOCATION_SERVICE

    else -> ScanReadiness.READY
}

/**
 * 首页：Material 3 原生结构 —— Scaffold + CenterAlignedTopAppBar + Card / ListItem / Button，
 * 底部固定展示从 BuildConfig 读取的版本号。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(state: UiState, viewModel: MainViewModel) {
    val context = LocalContext.current

    var showCameraDenied by remember { mutableStateOf(false) }
    var showBleDenied by remember { mutableStateOf(false) }
    var showLocationNeeded by remember { mutableStateOf(false) }
    // 权限齐备后由该标记驱动一次「进入扫码」的收尾动作
    var pendingScan by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) pendingScan = true else showCameraDenied = true
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.isNotEmpty() && result.values.all { it }) pendingScan = true else showBleDenied = true
    }

    // 进入首页自动申请一次蓝牙权限，省掉用户点按钮才发现缺权限的来回
    LaunchedEffect(Unit) {
        if (!PermissionUtils.hasBlePermissions(context)) {
            blePermissionLauncher.launch(PermissionUtils.bleRuntimePermissions())
        }
    }

    // 权限就绪后再判断定位服务与相机，最终跳转扫码页
    LaunchedEffect(pendingScan) {
        if (!pendingScan) return@LaunchedEffect
        pendingScan = false
        when (checkScanReadiness(context)) {
            ScanReadiness.READY -> {
                if (PermissionUtils.hasCameraPermission(context)) {
                    viewModel.openScanner()
                } else {
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }

            ScanReadiness.NO_LOCATION_SERVICE -> showLocationNeeded = true
            ScanReadiness.NO_BLE_PERMISSION -> showBleDenied = true
        }
    }

    val onScanClick: () -> Unit = {
        when {
            !PermissionUtils.hasBlePermissions(context) ->
                blePermissionLauncher.launch(PermissionUtils.bleRuntimePermissions())

            !PermissionUtils.hasCameraPermission(context) ->
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)

            else -> pendingScan = true
        }
    }

    val onReconnectClick: (RecentDevice) -> Unit = { device ->
        if (!state.bluetoothEnabled) {
            openBluetoothSettings(context)
        } else {
            viewModel.reconnect(device)
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("墨水屏输入") },
                actions = {
                    IconButton(onClick = viewModel::openAbout) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = "关于"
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
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        text = "扫码连接墨水屏，用手机舒服地打字，再发送到屏幕上显示。",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!state.bluetoothEnabled) {
                    item { BluetoothOffCard(onOpenSettings = { openBluetoothSettings(context) }) }
                } else {
                    item {
                        Button(
                            onClick = onScanClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                        ) {
                            Text(
                                text = "扫描二维码连接",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    }
                }

                item {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "最近连接的设备",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                if (state.recentDevices.isEmpty()) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "还没有连接记录，先扫一次墨水屏上的二维码吧。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                } else {
                    items(state.recentDevices) { device ->
                        RecentDeviceCard(
                            device = device,
                            enabled = state.bluetoothEnabled,
                            onReconnect = { onReconnectClick(device) }
                        )
                    }
                }
            }

            HorizontalDivider()
            // 页面底部固定展示作者、版本号与开源协议，只显示 versionName（如「版本 1.1.1」），不再附带 versionCode
            Text(
                text = "Tonan海棠-MRWmrfox-版本 ${BuildConfig.VERSION_NAME} -以 AGPL-3.0 + Commons Clause 开源协议开源",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp)
            )
        }
    }

    if (showCameraDenied) {
        PermissionDialog(
            title = "需要相机权限",
            message = "扫码要用相机读取墨水屏上的配对二维码。\n\n你也可以在首页点击「最近连接的设备」直接重连，不需要相机权限。",
            onConfirm = {
                showCameraDenied = false
                openAppSettings(context)
            },
            onDismiss = { showCameraDenied = false }
        )
    }

    if (showBleDenied) {
        PermissionDialog(
            title = "需要蓝牙权限",
            message = "连接墨水屏需要「附近的设备 / 蓝牙扫描与连接」权限，否则无法发现设备。请在系统设置中允许本应用的蓝牙权限。",
            onConfirm = {
                showBleDenied = false
                openAppSettings(context)
            },
            onDismiss = { showBleDenied = false }
        )
    }

    if (showLocationNeeded) {
        PermissionDialog(
            title = "需要打开定位服务",
            message = "Android 11 及以下系统把 BLE 扫描归类为定位用途，定位服务关闭时扫不到任何设备。请打开系统定位服务后重试。",
            onConfirm = {
                showLocationNeeded = false
                openLocationSettings(context)
            },
            onDismiss = { showLocationNeeded = false }
        )
    }
}

@Composable
private fun BluetoothOffCard(onOpenSettings: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "蓝牙未打开",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "连接墨水屏需要先打开手机蓝牙。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            TextButton(onClick = onOpenSettings) { Text("打开蓝牙设置") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentDeviceCard(device: RecentDevice, enabled: Boolean, onReconnect: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text("配对码 ${device.pairingCode}") },
            supportingContent = {
                Text(
                    text = listOfNotNull(device.name, device.address).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall
                )
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onReconnect, enabled = enabled) { Text("重连") }
                }
            }
        )
    }
}

@Composable
private fun PermissionDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("去设置") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("知道了") } }
    )
}
