package com.mrwmrfox.inkscreeninput.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.mrwmrfox.inkscreeninput.BuildConfig
import com.mrwmrfox.inkscreeninput.R

/**
 * 关于页：展示应用信息、版权声明与完整许可证全文。
 *
 * AGPL-3.0 第 5(d) / 第 13 条要求交互式界面展示 Appropriate Legal Notices，
 * 因此这里把版权、免责、无 warranty 与协议查看方式都明确列出，
 * 并附带 LICENSE 全文（res/raw/license.txt，与仓库根目录的 LICENSE 同源）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    // 许可证全文较长，只在首次进入时读一次
    val context = LocalContext.current
    val licenseText = remember(context) {
        runCatching {
            context.resources.openRawResource(R.raw.license)
                .bufferedReader()
                .use { it.readText() }
        }.getOrElse {
            "无法读取内置许可证文本（res/raw/license.txt）。\n请到项目仓库查看 LICENSE 文件。"
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("关于") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // ---------------- 应用信息 ----------------
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = "墨水屏输入",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "版本 ${BuildConfig.VERSION_NAME}（versionCode ${BuildConfig.VERSION_CODE}）",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "包名 ${BuildConfig.APPLICATION_ID}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "作者：Tonan海棠-MRWmrfox",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // ---------------- 版权声明 ----------------
            Text(
                text = "版权声明",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Copyright © 2026 Tonan海棠-MRWmrfox",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "本程序是自由软件：你可以按许可证条款重新分发和/或修改它。" +
                    "在 AGPL-3.0 + Commons Clause 条款下发布，" +
                    "禁止将本软件或其衍生作品作为收费产品 / 服务对外提供。",
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(Modifier.height(16.dp))

            // ---------------- 许可证摘要 ----------------
            Text(
                text = "开源协议",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "本项目采用 AGPL-3.0 + Commons Clause 组合协议，完整条款见下方全文及仓库中的 LICENSE 文件。",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "SPDX 标识：AGPL-3.0-only AND Commons-Clause",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "· GNU Affero General Public License v3.0：最强 copyleft 协议，" +
                    "衍生作品与网络服务场景均需以相同协议开源。",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "· Commons Clause v1.0：在上述全部权利之外，额外禁止「出售本软件」。",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "注意：叠加 Commons Clause 后本项目属于 source-available，" +
                    "严格意义上不再是 OSI 定义下的「开源软件」。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(16.dp))

            // ---------------- 无 warranty 声明 ----------------
            Text(
                text = "免责声明",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "本程序按「现状」提供，不附带任何明示或默示的担保。" +
                    "在法律允许的最大范围内，作者不对使用本程序造成的任何损失承担责任。",
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(Modifier.height(20.dp))

            // ---------------- 许可证全文 ----------------
            Text(
                text = "许可证全文",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "The Commons Clause + GNU AGPL-3.0",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Text(
                    text = licenseText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    ),
                    modifier = Modifier.padding(16.dp)
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
