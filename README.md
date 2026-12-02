# 墨水屏输入（InkScreenInput）

**作者：Tonan海棠-MRWmrfox**

一个纯本地的 Android 手机端「键盘外设」应用：扫描墨水屏上的配对二维码 → 通过 BLE 连接设备 → 在手机上舒服地打字 → 分帧发送到墨水屏显示。

全程不联网，无账号、无后端，纯点对点。

> 📄 **想让你的墨水屏应用也支持「手机扫码输入」？**
> 把 [`DOCS/phone-input-guide.md`](DOCS/phone-input-guide.md) 上传给 AI Agent，它会照着文档在你的项目里实现蓝牙二维码输入功能。详见[「在你自己的项目里集成蓝牙输入」](#在你自己的项目里集成蓝牙输入)。

## 技术栈

| 项 | 说明 |
| --- | --- |
| 语言 | Kotlin |
| UI | Jetpack Compose + Material Design 3 |
| 扫码 | ZXing（`com.journeyapps:zxing-android-embedded`） |
| 最低版本 | minSdk 26 / targetSdk 34 / compileSdk 34 |
| 包名 | `com.mrwmrfox.inkscreeninput` |

## 环境要求

| 项 | 要求 |
| --- | --- |
| JDK | 17 |
| Android SDK Platform | Android 14（API 34） |
| Build-Tools | 34.0.0 |
| Gradle | 8.2（Wrapper 已内置） |

> 模拟器不支持 BLE，请使用真机调试。

## 编译

用 Android Studio 打开本工程根目录（包含 `settings.gradle.kts` 的那一层），等待 Gradle Sync 完成后直接 Run。

命令行方式：

```bash
./gradlew assembleDebug     # macOS / Linux
gradlew.bat assembleDebug   # Windows
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

## 使用流程

1. 在墨水屏上打开「手机输入」页面，屏幕上会出现配对二维码（`XTINPUT:1:A7F3` 形式）。
2. 打开本应用，点「扫描二维码连接」，把二维码放进取景框（暗光可开手电筒）。
3. 识别成功后自动连接：正在扫描 → 正在连接 → 正在发现服务 → 已连接。
   - 15 秒未找到设备会提示排查建议，可点「重新扫描」。
   - 连接失败自动重试最多 2 次。
4. 进入输入页后输入框自动聚焦，输入文字 → 点「发送」。
   - 实时显示字节数与包数，超过 256 字节时按钮禁用并提示超出量。
   - 结果提示：`已发送到墨水屏` / `文字太长，设备没有接收` / `传输出错，请重试` / `已发送，但没收到设备确认`。
5. 首页「最近连接的设备」会记住上次成功连接的设备，点一下即可免扫码重连。
6. 首页右上角 ⓘ 打开「关于」页，可查看应用版本、版权声明与完整许可证全文。

## 权限

| 权限 | 适用版本 | 用途 |
| --- | --- | --- |
| `CAMERA` | 全版本 | 扫描配对二维码 |
| `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` | Android 12+ | 扫描与连接 BLE 设备 |
| `BLUETOOTH` / `BLUETOOTH_ADMIN` | Android 11 及以下 | 旧版蓝牙接口 |
| `ACCESS_FINE_LOCATION` | Android 11 及以下 | 旧系统把 BLE 扫描归类为定位用途 |

Android 12+ 已声明 `neverForLocation`，不索取位置信息；Android 11 及以下还需打开系统「定位服务」开关，否则扫不到设备。

## 协议要点

### GATT 标识

| 角色 | UUID |
| --- | --- |
| SERVICE | `f3a2c001-0000-4000-8000-000000000001` |
| INBOX（手机写） | `f3a2c002-0000-4000-8000-000000000002` |
| STATUS（设备回执） | `f3a2c003-0000-4000-8000-000000000003` |

### 二维码

格式 `XTINPUT:1:<4 位十六进制配对码>`，前缀或版本不匹配会被拒绝并继续扫描。

### 设备筛选

设备广播不宣告服务 UUID，因此做全量扫描，在回调内按 `manufacturer_data`（company id `0xFFFF` 后跟 4 字节 ASCII 配对码）精确匹配，广播名 `XT-INPUT-<配对码>` 仅作兜底，保证附近有多台同类设备时不会连错。

### 数据帧

每包（一次 GATT 写入）：

```
字节 0    : seq  序号，首包 0x00，每包 +1，超过 255 回绕
字节 1    : flag 0x00 = 后面还有包，0x01 = 最后一包
字节 2..N : 该段文本的 UTF-8 原始字节
```

- 单包 body 长度 = `(MTU - 3) - 2`，MTU 取 `onMtuChanged` 协商的实际值（请求 247，兜底 23）
- 按字节切分，允许切开多字节字符（设备端整体解码，emoji 不乱码）
- 单条消息上限 256 字节

### 回执

订阅 STATUS 的 notify，收到 `OK` / `TOO_LONG` / `BAD_FRAME`；3 秒无回执则提示「已发送，但没收到设备确认」。

## 工程结构

```
InkScreenInput/
├── settings.gradle.kts / build.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
├── gradle/wrapper/
├── DOCS/
│   └── phone-input-guide.md   # ★ 设备侧接入指南（给 AI Agent 用）
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/mrwmrfox/inkscreeninput/
        │   ├── MainActivity.kt          # 入口 Activity + 蓝牙状态监听
        │   ├── MainViewModel.kt         # 页面状态机与 BLE 粘合层
        │   ├── model/Protocol.kt        # UUID、协议常量、二维码解析
        │   ├── ble/BleFrameCodec.kt     # 分包 / 解包
        │   ├── ble/BleController.kt     # GATT 状态机、扫描、订阅、逐包写入
        │   ├── data/RecentDeviceStore.kt # 最近连接设备
        │   ├── util/PermissionUtils.kt   # 权限与定位服务判断
        │   └── ui/                       # 五个页面 + Material 3 主题
        └── res/
            └── raw/license.txt         # 许可证全文（「关于」页展示）
```

## 在你自己的项目里集成蓝牙输入

本仓库除了提供手机端 APK 外，还提供一份**设备侧接入指南**：

📄 **[`DOCS/phone-input-guide.md`](DOCS/phone-input-guide.md)**

它描述了如何让任意 XTApp 应用获得「手机扫码输入」能力：墨水屏作为蓝牙外设广播配对码二维码 → 手机 App 扫码 → BLE 传回文字 → 自动填入应用的输入位置。

**用法：把 `DOCS/phone-input-guide.md` 上传给你的 AI Agent**，它会依据文档中的协议约定、分包实现、界面接线和生命周期清单，直接在你的项目里完成蓝牙二维码输入功能的建设，无需你再手工搬运协议细节。文档已按「AI 能直接照做」的结构组织，包含可直接复制的 `app/ble.lua` 完整实现与 `index.lua` 接线示例。

文档覆盖的内容：

| 章节 | 内容 |
| --- | --- |
| manifest | `api` ≥ 2.19、`permissions: ["ble"]` 的加法与踩坑提醒 |
| `app/ble.lua` | GATT Server + 分包协议完整实现，零业务依赖，可直接复制 |
| 界面接线 | 输入页 + 配对页示例，`Ble.on_text` 回调即业务写入点 |
| 语言词条 | 中英文提示文案 |
| 生命周期 | 启动、超时、断连、离开页面各阶段该调什么 |
| 常见问题 | 预览无蓝牙、扫不到设备、状态错乱等排查 |
| 附录 A | 与本 APK 完全一致的协议对照表（UUID / 帧格式 / 回执） |

> 设备侧实现（Lua）与手机侧实现（Kotlin）通过附录 A 的协议表绑定，两侧均无需改动协议本身。

## release 签名

签名配置从工程根目录的 `keystore.properties` 读取，该文件与 `keystore/` 目录均已写入 `.gitignore`，**不要提交到版本库**。

```bash
mkdir keystore
keytool -genkeypair -v \
  -keystore keystore/inkscreen-release.jks \
  -storetype PKCS12 -alias inkscreen \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=你的名字,O=你的组织,C=CN"

cat > keystore.properties <<'EOF'
storeFile=keystore/inkscreen-release.jks
storePassword=你的storePassword
keyAlias=inkscreen
keyPassword=你的storePassword
EOF

./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

> 同一包名的后续版本必须使用同一把密钥签名，否则无法覆盖安装。密钥请离线备份，丢失后只能换包名重新发版。

## 许可证

本项目采用 **AGPL-3.0 + Commons Clause** 组合协议，完整条款见 [LICENSE](LICENSE)。

- 基础协议：GNU Affero General Public License v3.0（最强 copyleft，衍生作品与网络服务场景均需开源）
- 附加条件：Commons Clause v1.0 —— 在上述全部权利之外，额外禁止「出售本软件」

SPDX 标识：`AGPL-3.0-only AND Commons-Clause`

简单说：你可以自由使用、修改、二次分发，但**不得将本软件或其衍生作品作为收费产品 / 服务对外提供**。

> 注意：叠加 Commons Clause 后本项目属于 source-available，严格意义上不再是 OSI 定义下的「开源软件」。

### 版权

```
Copyright © 2026 Tonan海棠-MRWmrfox

本程序是自由软件：你可以按许可证条款重新分发和/或修改它。
在 AGPL-3.0 + Commons Clause 条款下发布，禁止将本软件或其衍生作品
作为收费产品 / 服务对外提供。
```

> 若你 fork 或二次开发并对外分发，请保留上述版权声明，并按 [LICENSE](LICENSE) 要求以相同协议发布你的衍生作品。

