# XTApp「手机扫码输入」通用接入文档

> 本文档说明如何给任意 XTApp 加「手机扫码输入」能力：用户在墨水屏上点一个按钮，屏幕显示二维码，手机 App 扫码后用蓝牙把文字传进来，自动填入应用的输入位置。文档面向读得懂代码的 AI 或开发者，读完应能在全新应用中复现同样的功能。

## 0. 一句话原理

墨水屏设备作为**蓝牙外设（GATT Server）**广播一个带**配对码**的服务；手机 App 扫码得到配对码 → 通过 BLE 连上墨水屏 → 把文字**分包写入** → 墨水屏收齐后回调业务代码。

- 设备侧：`ctx.ble:serve` 实现 GATT Server。
- 手机侧：需要配套的 Android 扫码 APK（协议见「附录 A」）。
- 二维码**不承载文字**，只承载配对码（`XTINPUT:1:A7F3`），二维码是「发现设备」的引导。
- 全程点对点，不需要服务器、不需要 Wi-Fi、不需要账号。

## 1. 需要改 manifest

在 `manifest.json` 里加：

```json
{
  "api": "2.19",
  "requires": ["ui"],
  "permissions": ["ble"]
}
```

要点（踩坑提醒）：

- `api` 必须 ≥ 2.19，否则 `permissions: ["ble"]` 打包会报错。
- `permissions` 写 `ble` 才有 `ctx.ble`；能力缺失时 `ctx.ble` 是 `nil`。
- **`requires` 里不要写 `ble`**：写了之后 X4 预览直接打不开，且无蓝牙机型装不上。正确做法是代码里判断 `ctx.ble == nil`。
- `requires: ["ui"]` 是要用界面库 `ui:field`/`ui:column` 时需要的；如果你自己的页面完全 `g` 自绘、不用界面库，也可以不加，但本文示例代码按「有界面库」写。
- 锁屏会话里 `serve` 不可用（返回 `nil, "inactive"`），所以本功能只能在主程序里用。

## 2. 文件结构与模块接口

按工程惯例拆开，方便其他应用复用：

```
app/
  ble.lua    # 蓝牙外设 + 分包协议，不依赖任何业务 —— 直接复制
  kit.lua    # 按键提示/命中/降字号工具 —— 按需复制
index.lua    # 页面与接线：输入页 + 配对页 + Ble.on_text 回调 —— 照抄示例
```

`app/ble.lua` 对外接口（这是本模块的全部公共 API）：

| 函数 | 作用 |
| --- | --- |
| `Ble.on_text(fn)` | 注册收到文字的回调 `function(ctx, text)`。页面在 `on_load` 里调一次 |
| `Ble.start(ctx)` | 生成新配对码并开始广播。返回 `true, nil` 或 `false, "no_ble"/"serve_failed"` |
| `Ble.close(ctx)` | 停广播、撤服务。页面离开、超时、收到文字后都要调 |
| `Ble.reset()` | 把状态清成 `idle`，下次可以再开新配对 |
| `Ble.state()` | `"idle"` / `"serving"` / `"paired"` / `"done"` / `"failed"` / `"unsupported"` |
| `Ble.code()` | 当前配对码（4 位大写十六进制），未启动为 `nil` |
| `Ble.paired()` | 手机是否已连上 |
| `Ble.max_bytes()` | 单条文字上限（256） |

## 3. app/ble.lua —— 核心模块（可直接复制）

这个文件不依赖任何业务模块，收到文字通过 `on_text(ctx, text)` 交给调用方。完整实现如下：

```lua
-- 手机扫码输入：设备当蓝牙外设（GATT Server），手机 App 扫码后连上来写文字。
-- 本文件不依赖任何业务模块：收到的文字通过 on_text 回调交给调用方。
local M = {}

-- 128 位 UUID，三处必须与手机 App 完全一致。
local SERVICE = "f3a2c001-0000-4000-8000-000000000001"
local INBOX   = "f3a2c002-0000-4000-8000-000000000002"  -- 手机写
local STATUS  = "f3a2c003-0000-4000-8000-000000000003"  -- 设备回执（read + notify）

local MAX_TOTAL = 256           -- 单条消息字节上限
local TTL_MS = 5 * 60 * 1000    -- 配对码有效期

local state = "idle"            -- idle/serving/paired/done/failed/unsupported
local code = nil
local svc = nil
local peer = nil
local seq = nil
local pieces = {}
local total = 0
local timer = nil
local on_text = nil

local function reset_conv()
  seq, pieces, total = nil, {}, 0
end

local function gen_code(ctx)
  local hex = "0123456789ABCDEF"
  local out = ""
  for _ = 1, 4 do
    local v = ctx.random:bytes(1):byte(1) % 16
    out = out .. hex:sub(v + 1, v + 1)
  end
  return out
end

local function reply(text)
  if not (svc and peer) then return end
  svc:set_value(STATUS, text)
  svc:notify(STATUS, text)
end

local function on_data(ctx, data)
  if #data < 2 then return end
  local s, flag, body = data:byte(1), data:byte(2), data:sub(3)
  if flag ~= 0 and flag ~= 1 then return end

  if seq == nil then
    if s ~= 0 then return end
    seq, pieces, total = 0, {}, 0
  elseif s ~= seq then
    reset_conv()
    reply("BAD_FRAME")
    return
  end

  seq = (seq + 1) % 256
  pieces[#pieces + 1] = body
  total = total + #body

  if flag == 0 then return end
  if total > MAX_TOTAL then
    reset_conv()
    reply("TOO_LONG")
    return
  end

  local text = table.concat(pieces)
  reset_conv()
  state = "done"
  reply("OK")
  if on_text then on_text(ctx, text) end
  ctx:invalidate()
end

function M.on_text(fn) on_text = fn end

function M.start(ctx)
  if state == "serving" or state == "paired" then return true end
  if svc then M.close(ctx) end

  code = gen_code(ctx)
  reset_conv()
  peer = nil

  if not ctx.ble then
    state = "unsupported"
    return false, "no_ble"
  end

  state = "serving"
  local s, err = ctx.ble:serve({
    name = "XT-INPUT-" .. code,
    service = SERVICE,
    chars = {
      { uuid = INBOX, write = true, write_no_response = true },
      { uuid = STATUS, read = true, notify = true },
    },
    advertise = {
      interval_ms = 100,
      manufacturer_data = "\xff\xff" .. code,
    },
  }, {
    on_connect = function(c, service, p)
      peer = p
      state = "paired"
      reset_conv()
      reply("READY")
      c:invalidate()
    end,
    on_write = function(c, service, uuid, data)
      if uuid == INBOX then on_data(c, data) end
    end,
    on_disconnect = function(c, service, err)
      peer = nil
      if state == "paired" then state = "serving" end
      reset_conv()
      c:invalidate()
    end,
  })

  if not s then
    state = "failed"
    code = nil
    return false, err or "serve_failed"
  end
  svc = s

  if timer then timer:cancel() end
  timer = ctx:after(TTL_MS, function()
    M.close(ctx)
    ctx:invalidate()
  end)
  return true
end

function M.close(ctx)
  if timer then timer:cancel() timer = nil end
  if svc then
    local s = svc
    svc = nil
    s:close()
  end
  peer = nil
  reset_conv()
  if state ~= "done" then state = "idle" end
end

function M.state() return state end
function M.code() return code end
function M.paired() return peer ~= nil end
function M.max_bytes() return MAX_TOTAL end

function M.reset() state = "idle" end

return M
```

## 4. 界面接线（index.lua 示例）

思路：一个普通输入框页 + 一个配对页。配对页显示二维码、配对码、状态。收到文字后 `Ble.on_text` 回调里写进业务状态、关广播、切回输入页。**只有配对页需要新代码，输入页是你应用自己的东西，把回调里 `Doc.set(text)` 换成你的业务写入即可。**

```lua
-- index.lua —— 以下只列改动点，省略你应用原有的输入框绘制
local Ble = require("app.ble")
local Kit = require("app.kit")

local ui, S, F
local page = "edit"          -- "edit" 你的输入页 / "pair" 配对页
local qr, qr_code            -- 二维码图像缓存

function on_load(ctx)
  F = { title = ctx.fonts:size(30), body = ctx.fonts:size(24), small = ctx.fonts:size(20) }
  ui = ctx.ui:create()

  -- ★ 关键：手机写完一条后做什么。把 text 写进你的业务状态。
  Ble.on_text(function(c, text)
    my_set_text(text)        -- ← 换成你应用的写入函数
    remember(c)
    Ble.close(c)
    Ble.reset()
    page = "edit"
    c:invalidate()
    if c.capabilities.dialog then c.dialog:toast(c.i18n:t("pair.received")) end
  end)
end

-- 配对页：画标题、配对码、二维码、状态行、取消按钮
local function draw_pair(ctx, g)
  local W = g:size()
  local img = ensure_qr(ctx)
  local cx = W // 2

  g:text(cx, 56, ctx.i18n:t("pair.title"), { font = F.title, align = "center", valign = "middle" })
  g:text(cx, 100, ctx.i18n:t("pair.code", { code = Ble.code() or "----" }),
    { font = F.body, align = "center", valign = "middle" })

  if img then
    local qy = 128
    g:rect(cx - img.width // 2 - 8, qy - 8, img.width + 16, img.height + 16,
      { radius = S.radius, line_width = S.line })
    g:image(img, cx - img.width // 2, qy)
    local ly = qy + img.height + 46
    g:text(cx, ly, ctx.i18n:t("pair.scan"), { font = F.small, align = "center", valign = "middle" })
    g:text(cx, ly + 34, pair_status(ctx), { font = F.body, align = "center", valign = "middle" })
  end
  ui:button("pairback", { x = S.margin, y = H - S.control - 16, w = W - 2 * S.margin, h = S.control,
    radius = S.radius, text = ctx.i18n:t("pair.back") })
end

local function ensure_qr(ctx)
  local code = Ble.code()
  if not code then return nil end
  if qr and qr_code == code then return qr end
  local img = ctx.qr:encode("XTINPUT:1:" .. code, { size = 260, ecc = "medium" })
  if not img then return nil end
  qr, qr_code = img, code
  return img
end

local function pair_status(ctx)
  local st = Ble.state()
  if st == "paired" or (st == "serving" and Ble.paired()) then return ctx.i18n:t("pair.paired") end
  if st == "unsupported" then return ctx.i18n:t("pair.no_ble") end
  if st == "failed" or st == "idle" then return ctx.i18n:t("pair.fail") end
  return ctx.i18n:t("pair.serving")
end

-- 入口页「用手机输入」按钮触发
local function open_pair(ctx)
  local ok, why = Ble.start(ctx)
  if not ok and why ~= "no_ble" then
    -- serve 失败要提示，但无蓝牙时仍进配对页显示说明
  end
  page, qr, qr_code = "pair", nil, nil
  ctx:invalidate()
end

-- on_draw：本应用画完自己的后，如果 page=="pair" 画配对页
function on_draw(ctx, g)
  g:clear()
  ui:begin_frame(g)
  if page == "pair" then draw_pair(ctx, g)
  else draw_my_edit(ctx, g) end
  ui:end_frame()
  Kit.key_hints(ctx, g)   -- 无触摸机型底部按键提示
end

-- on_input：配对页返回键先回输入页；最外层的输入页返回键交给系统退出
function on_input(ctx, ev)
  if page == "pair" and ev.type == "key" and ev.key == "back" then
    if ev.phase ~= "up" then return true end
    Ble.close(ctx); Ble.reset()
    page = "edit"; qr = nil
    ctx:invalidate()
    return true
  end
  local id, action = ui:handle_event(ev)
  if action then
    if action == "activate" and id == "phone" then open_pair(ctx); return true end
    if action == "activate" and id == "pairback" then
      Ble.close(ctx); Ble.reset()
      page = "edit"; qr = nil
      ctx:invalidate(); return true
    end
    ctx:invalidate(); return true
  end
  if ev.type == "key" and ev.key == "back" then
    if ev.phase == "up" and ui:editing() then ui:stop_edit(); ctx:invalidate(); return true end
    return false
  end
  return false
end

-- on_leave：无论在哪一页都要关广播
function on_leave(ctx)
  Ble.close(ctx)
end
```

注意点：

- `ui:field`/`ui:button` 在 `ui:begin_frame` 与 `ui:end_frame` 之间声明；`g:image` 画二维码也在帧内，可以混用。
- 配对页的返回键一定要自己处理（`ev.key == "back"` 且 `page == "pair"` 时回输入页，返回 true），否则会直接退出应用。
- 收到文字后务必 `Ble.close` 关广播，否则 5 分钟超时前一直耗电。
- 进入配对页时 `qr = nil`，确保每次新的配对码生成新二维码。
- `ctx.qr:encode` 是**必有能力**（不需要在 `requires` 写），内容最长 1024 字节。二维码自带 4 模块白边。

## 5. 语言词条

在 `lang/zh.tsv`、`lang/en.tsv` 里加（键名按需调整）：

```
pair.title	用手机输入
pair.code	配对码 {code}
pair.scan	用手机 App 扫这个二维码
pair.serving	等待手机连接…
pair.paired	手机已连接，等它发送
pair.received	收到手机发来的文字
pair.back	取消
pair.fail	蓝牙没能启动，请重试
pair.no_ble	这台设备没有蓝牙，手机输入只在墨水屏上可用
```

## 6. 生命周期与超时（容易漏）

| 时机 | 该做什么 |
| --- | --- |
| `on_load` | `Ble.on_text(...)` 注册回调 |
| 点「用手机输入」 | `Ble.start(ctx)` |
| 配对页显示中 | 手机可随时连；连上 `on_connect` 触发，状态变 `paired` |
| 收到完整文字 | `on_data` 里：`Ble.close` → 回调 `on_text` → 页面切回输入页 |
| 5 分钟没手机连 | `Ble.close` 自动触发，页面状态变 `idle` |
| 用户取消 | 返回键/取消按钮 → `Ble.close` + `Ble.reset` |
| `on_leave` | 一定 `Ble.close`，否则广播泄漏 |

## 7. 常见问题速查

- **预览里点「用手机输入」显示没有蓝牙？** 正常。X4 Studio 预览不支持 BLE，`ctx.ble` 是 `nil`。真机才能完整验证。
- **手机扫码后墨水屏一直「等待手机连接」？** 设备侧广播是好的，问题在手机 App 扫描/连接：看 App 卡在哪一步。常见：手机蓝牙权限/定位权限没开（Android 11 以下扫码需要定位权限）、没有 active scan 拿不到广播名、扫描只用 service UUID 过滤不可靠（应三种条件兜底）。
- **广播成功但状态显示错误？** 检查 `Ble.state()` 是否被正确维护：`serve` 失败要回 `"failed"`，不能停在 `"serving"`。
- **重复点「用手机输入」**：`Ble.start` 里 `state == "serving"` 时直接返回 true，不会重复广播。
- **配对码超时后想再连**：`Ble.close` 后用户再点按钮会生成**新配对码**，旧二维码失效。
- **收到文字后马上要再发一条**：`on_text` 回调最后 `Ble.reset()` 清状态，再次进入配对页会新开广播。如果希望一次会话能连续收多条，就在回调里**不 close**，让广播保持，只把页面留在配对页。

## 8. 接入其他应用的差异点

把本项目 (`hello_world-79394099`) 作为基版改造成你的应用，需要改的地方：

| 项 | 你已有的 | 要点 |
| --- | --- | --- |
| 输入框 | 你的业务输入控件 | 只需在 `Ble.on_text` 回调里把 `text` 写进你的状态 |
| 配对页 | 复制示例的 `draw_pair` | 二维码、配对码、状态行、取消按钮都在这里 |
| 入口按钮 | 你的页面加一个「用手机输入」 | 点击调 `Ble.start` 进配对页 |
| 存档 | `ctx.state` 或你的存档 | 收到文字后按你自己的方式保存 |
| manifest | 你的应用 | 加 `permissions: ["ble"]`，`api` ≥ 2.19 |

蓝牙模块、协议、二维码格式、回执语义都与 App 侧绑定，**不需要改**；除非你要换配对码位数或文字上限（同时改 APK 协议）。

## 附录 A：手机 APK 协议（供对接）

下表与手机端 APK 的实现完全一致：

| 项 | 值 |
| --- | --- |
| 二维码内容 | `XTINPUT:1:<4 位配对码>`（例 `XTINPUT:1:A7F3`） |
| 广播名 | `XT-INPUT-<配对码>`（在扫描响应里） |
| manufacturer_data | `FF FF` + 4 字节 ASCII 配对码 |
| SERVICE | `f3a2c001-0000-4000-8000-000000000001` |
| INBOX（手机写） | `f3a2c002-0000-4000-8000-000000000002` |
| STATUS（回执） | `f3a2c003-0000-4000-8000-000000000003` |
| 每包 | 字节0 = seq（0 起,+1,256 回绕）；字节1 = flag（0 还有/1 最后）；字节2.. = UTF-8 body |
| 单包 body | `(MTU - 3) - 2` 字节 |
| 整条上限 | 256 字节 |
| 回执 | 连上 `READY`；收齐 `OK`；超长 `TOO_LONG`；序号断 `BAD_FRAME` |

手机侧 Android 实现要点：

- 权限：Android 12+ 需 `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT`；Android 11- 还需定位权限。
- 扫描用 `ScanFilter.setServiceUuid` + 过滤 manufacturer_data 配对码兜底，开 active scan。
- 连接后 `requestMtu(247)`，用实际 MTU 分包。
- 写特征必须等上一包 `onCharacteristicWrite` 回调再发下一包。
- 订阅回执要手动写 CCCD（0x2902）0x01 0x00。