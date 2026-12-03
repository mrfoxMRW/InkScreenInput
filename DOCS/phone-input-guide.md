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

## 蓝牙扫码输入与二维码显示：问题复盘

> 记录「手机扫码输入」功能在模块化重构后出现的两类问题：模块漏引用、BLE 广播 busy 死状态、二维码缓存键不一致。
> 三个问题症状相近（扫码页退化成只显示 `XTINPUT:1:xxxx` 字符串），但根因完全不同，逐个说明。

---

### 背景

应用原为单个 `index.lua`（约 5372 行），后拆分为 `core/`、`ui/`、`domain/` 多个模块，每个文件控制在 800 行内。
拆分采用「函数体逐字搬运 + 跨模块引用改写」的方式，拆完只验证了主页、设置页、密钥库、弹窗等**主路径**，
扫码输入这类**子页面内嵌功能**没有被覆盖，以下问题都是那次拆分遗留下来的。

三个问题的共同表象：

| 症状 | 实际根因 |
| --- | --- |
| 扫码页只显示 `XTINPUT:1:44a1`，没有二维码 | 缓存键读写变量名不一致（见问题三）／busy 时配对码被作废（见问题二）／旧二维码图未释放累积到图像上限（见问题四） |
| 切换名称/密钥框后码不刷新、图消失 | 模块漏引用，切换框的动作被静默吞掉（见问题一） |
| 反复切换几次后一直出不来二维码 | BLE 服务未释放完撞 busy，被判死（见问题二） |

---

### 问题一：重构拆分导致模块漏引用（静默失败）

#### 症状

扫码模式下在「名称」和「密钥」两个输入框之间来回切换，二维码不刷新、缓存图被清空，界面只剩默认字符串。

#### 根因

`core/util.lua` 顶部只写了：

```lua
local env = require("core.env")
```

但该文件的 `leave_input_page` / `rescan_for_zone` 里调用了蓝牙模块：

```lua
local function rescan_for_zone(ctx, s, zone, force)
  if s.qr_mode ~= "scan" then return end
  local same = not force and (s.input_zone == zone) and Ble.qr_text() ~= nil   -- Ble 是 nil → 报错
  ...
  pcall(function() Ble.close(ctx) end)     -- 报错被 pcall 吞掉
  env.QR_CACHE_IMG, env.QR_CACHE_TEXT = nil, nil
  pcall(function() Ble.start(ctx) end)     -- 报错被 pcall 吞掉
end
```

`Ble` 是 `nil`，所以：

1. `Ble.qr_text()` 直接抛错，这个函数在 `on_input` 的 `pcall` 里被兜住 → 切换框的动作**整段没执行**；
2. `Ble.close` / `Ble.start` 包在 `pcall` 里，错误被吞掉 → 广播没停也没重启；
3. 二维码缓存却被清空了 → 图消失，只剩字符串。

**这类问题最危险的地方：错误被 `pcall` 吞掉，界面不崩、日志不报，只是行为悄悄失效。**

#### 同一批排查出的另一处

`core/state.lua` 的 `pin_digest`（访问密码摘要）调用了 `SHA1.hex`，同样漏了 `require("domain.sha1")`。
后果是生成密码摘要时报错，被容错逻辑兜住后退化为明文路径 —— **访问密码实际存成了明文**，属于安全问题。

#### 修复

```lua
-- core/util.lua
local env = require("core.env")
local Ble = require("domain.ble_input")   -- leave_input_page / rescan_for_zone 用

-- core/state.lua
local env = require("core.env")
local Validate = require("domain.validate")
local SHA1 = require("domain.sha1")       -- pin_digest（访问密码摘要）用
```

#### 如何系统性排查同类问题

不必靠肉眼。用脚本扫描每个文件：若某名字被当作模块使用（`X.` 或 `X:`），
但文件中既没有 `local X =`、也没有全局赋值、也不是函数参数，就是漏引用。

```js
const mods = ['Ble','Validate','Refresh','TOTP','B32','B64','SHA1','HMAC','U64'];
for (const f of listFiles().filter(f => f.path.endsWith('.lua'))) {
  const src = readFile(f.path);
  for (const m of mods) {
    const used = new RegExp('(^|[^\\w.:])' + m + '\\s*[.:]', 'm').test(src);
    if (!used) continue;
    const declared = new RegExp('local\\s+' + m + '\\s*=').test(src);
    const gdecl    = new RegExp('^\\s*' + m + '\\s*=\\s*require', 'm').test(src);
    const param    = new RegExp('function[^)]*\\([^)]*\\b' + m + '\\b').test(src);
    if (!declared && !gdecl && !param) log('漏引用: ' + f.path + ' → ' + m);
  }
}
```

同时反向核对「调用」与「注册」是否配平：统计所有 `env.f.NAME` 的**使用**和 `env.f.NAME =` 的**定义**，两边名字集合必须完全一致。
当前工程实测：**使用 131 个 / 定义 131 个，漏引用 0 处**。

---

### 问题二：反复切换框把 BLE 广播撞进死状态

#### 症状

在名称框和密钥框之间连续切换几次后，二维码再也不出现，稳定退化成只显示字符串，必须退出页面重进才恢复。

#### 根因

蓝牙服务 `close()` 之后，底层硬件需要一点时间才能真正释放。
而切换框的动作是「**停掉旧广播 → 立刻开新广播**」：

```lua
Ble.close(ctx)   -- 停旧
Ble.start(ctx)   -- 立刻开新，此时底层往往还没释放完 → serve 返回 busy
```

旧代码遇到 `busy` 的处理是**把码作废并判死**：

```lua
if not s then
  phase = "failed"
  code = nil                      -- ← 配对码被清空
  if err == "busy" then
    retry_timer = ctx:after(300, function()
      M.start(ctx)                -- ← 重试时又重新生成一个全新配对码
    end)
  end
  return false
end
```

于是形成恶性循环：

1. 码被清空 → `qr_text()` 返回 `nil` → 界面只能显示字符串；
2. 300 ms 后自动重试，但**每次重试都换一个新配对码**；
3. 用户在这 300 ms 内再点一下切换框 → 打断重试 → 再走一遍 close→start→又 busy；
4. 来回几次后彻底卡在 `failed`，界面永远画不出二维码。

根本设计缺陷：**把「底层暂时没就绪」当成了「启动失败」**。

#### 修复

把 `busy` 从「失败」改成一个**中间状态**，核心是两条：

**1. 拆出 `begin_serve(ctx, reuse)`，busy 重试时沿用同一个配对码**

```lua
-- reuse = false：生成新配对码（正常启动 / 换框）
-- reuse = true ：沿用当前码（busy 重试），绝不换码
local function begin_serve(ctx, reuse)
  if ctx.ble == nil then
    phase = "unsupported"; code = nil
    return false, "no_ble"
  end
  if not reuse then
    code = gen_code(ctx)
    retry_n = 0
  end
  ...
  local s, err = ctx.ble:serve({...}, { on_connect = ..., on_write = ..., on_disconnect = ... })
  if not s then return false, err or "serve_failed" end   -- 注意：失败时不清 code
  svc = s
  phase = "serving"
  retry_n = 0
  M.touch(ctx)
  return true
end
```

**2. `schedule_retry`：80 ms 快速重试，上限 15 次**

```lua
local function schedule_retry(ctx)
  retry_n = retry_n + 1
  if retry_n > 15 then
    phase = "failed"; code = nil
    pcall(function() ctx:invalidate() end)
    return
  end
  phase = "busy"                                  -- ← 独立中间态，界面据此显示「正在启动蓝牙…」
  retry_timer = ctx:after(80, function()
    retry_timer = nil
    local ok, err = begin_serve(ctx, true)        -- ← reuse = true，保留同一个码
    if ok then pcall(function() ctx:invalidate() end) return end
    if err == "busy" then schedule_retry(ctx)     -- 还没就绪就继续等
    else phase = "failed"; code = nil end
    pcall(function() ctx:invalidate() end)
  end)
  pcall(function() ctx:invalidate() end)
end
```

`M.start` 相应改为「busy 不算失败」：

```lua
function M.start(ctx)
  if phase == "serving" or phase == "paired" then return true end
  if phase == "busy" then return true end        -- 已有重试在跑，直接接受
  if svc then M.close(ctx) end
  ...
  local ok, err = begin_serve(ctx, false)
  if ok then return true end
  if err == "busy" then
    schedule_retry(ctx)
    return true                                  -- 界面照常画二维码，重试中自动就绪
  end
  return false, err or "serve_failed"
end
```

**效果**：撞上「还没释放完」时，配对码一直保留，界面始终有二维码可扫，广播一就绪手机立刻能连。

**状态机**（`phase` 的合法取值）：

```
idle → busy → serving → paired → (disconnect) → serving
                 ↓
              expired / failed / unsupported
```

#### 配套：绘制判断必须看「有没有码」，不能看状态标签

旧代码拿状态做判断：

```lua
local has_qr = (st == "serving" or st == "paired")     -- busy 被误判成「无码」
```

新增 `busy` 中间态后，这个判断会把重试期误认成没有二维码。
正确做法是**直接看配对码在不在**：

```lua
local has_qr = Ble.qr_text() ~= nil
```

状态标签只用来决定提示文案：

| phase | 提示文案 |
| --- | --- |
| `paired` | 手机已连接，请在手机上输入… |
| `serving` | 扫码后请在手机上输入… |
| `busy` | 正在启动蓝牙… |
| `expired` | 配对码已过期，点这里换新码 |
| `failed` | 启动蓝牙失败，请稍后重试或切回手动 |
| `unsupported` | 本机不支持蓝牙，请切回手动输入 |
| `idle` | 点右上「扫码」开始 |

> **通用原则**：界面该显示什么，取决于**数据状态**（有没有配对码），不取决于**流程状态**（处于哪个阶段）。
> 流程状态会新增中间态，数据状态不会骗人。

---

### 问题三：二维码缓存键读写不一致，导致每帧重复生成

#### 症状

刚进扫码页能正常显示二维码，切换两次框之后就只剩字符串 `XTINPUT:1:44a1`。

#### 根因

二维码本来有缓存：同一个码只生成一次图，之后复用。但重构时同一个变量被写成了两种名字：

```lua
-- 写入（多处）：忘了 env. 前缀 → 写进了一个裸全局变量 QR_CACHE_TEXT
env.QR_CACHE_IMG, QR_CACHE_TEXT = img, img and txt or nil

-- 读取（一处）：带了 env. 前缀
if env.QR_CACHE_IMG ~= nil and env.QR_CACHE_TEXT == txt then return env.QR_CACHE_IMG end
```

`env.QR_CACHE_TEXT` 永远是 `nil`，与 `txt` 永不相等 → **缓存永远不命中**。

后果链：

1. 每次 `on_draw` 都调用 `ctx.qr:encode()` 重新生成一张二维码位图；
2. 墨水屏每次刷新都要重画，等于每帧生成一张新图；
3. 生成次数累积后，运行时图像资源跟不上，`encode` 返回 `nil`；
4. `phone_qr_image` 返回 `nil` → 走「无图」分支 → 界面显示字符串。

这正好解释了「最开先是二维码，刷两次码后就变成字符串」。

#### 修复

**1. 统一变量名**（共 11 处读写全部改为 `env.QR_CACHE_TEXT`）

涉及文件：
`core/env.lua`（初始化）、`core/util.lua`（2 处清理）、`core/lifecycle.lua`（离开清理）、
`ui/draw_input.lua`（生成、命中、清理）、`ui/input_key.lua`（1 处清理）、`ui/input_touch.lua`（2 处清理）。

**2. 缓存键带上目标边长**

同一条码在不同版式尺寸下需要不同分辨率的图，不能混用：

```lua
local function phone_qr_image(ctx, side)
  local txt = Ble.qr_text()
  if not txt then env.QR_CACHE_IMG, env.QR_CACHE_TEXT = nil, nil return nil end
  local want = side or 200
  local key = txt .. "@" .. tostring(want)
  if env.QR_CACHE_IMG ~= nil and env.QR_CACHE_TEXT == key then return env.QR_CACHE_IMG end
  local img = nil
  pcall(function() img = ctx.qr:encode(txt, { size = want, ecc = "medium" }) end)
  env.QR_CACHE_IMG, env.QR_CACHE_TEXT = img, img and key or nil
  return img
end
```

**3. 按图像实际尺寸绘制，绝不放大**

`ctx.qr:encode` 返回的图像边长由宿主决定（取不超过请求边长的最大整模块尺寸），
强行拉伸会让模块边缘发糊，手机扫不动：

```lua
local iw = img.width or side
local ih = img.height or side
local draw_side = math.min(side, iw, ih)          -- 只缩不放
g:image(img, frame_x + (frame_side - draw_side) // 2,
              frame_y + (frame_side - draw_side) // 2,
        { w = draw_side, h = draw_side })
```

#### 检查清单

缓存类代码自查三问：

1. **读写是同一个变量吗？**（名字、作用域、前缀是否完全一致）
2. **缓存键足够区分吗？**（只放内容、还是内容 + 尺寸 + 参数）
3. **失效时机对吗？**（换码、换框、离开页面、连接状态变化时才清）

---

### 问题四：二维码图像没有按会话上限释放（第 9 次请求后失败）

#### 症状

修复问题二、三之后，二维码可以正常刷新很多次，但**次数多了还是会失败**——用户实测约在第 9 次屏幕全刷后不再出二维码，只能显示字符串。

#### 根因

`ctx.qr:encode` 返回的是**运行时图像**，计入一个会话的全局上限：

> 一个会话同时最多 8 张、合计 524288 字节，满了返回 `nil, "limit_exceeded"`。
> 不用的图要调用 `img:release()` 释放。

之前的缓存只写了变量（`env.QR_CACHE_IMG`），**从没调用过 `release()`**。
每次换码（切换名称/密钥框、蓝牙重连、过期换新码）都会新生成一张图、丢掉旧引用，
但旧图没有真正释放，8 张配额被慢慢占满。第 9 次生成时 `encode` 返回 `nil`，
界面退回字符串——和用户看到的「第九次全刷后消失」完全吻合。

#### 修复：边生成边释放

生成新图之前，先把缓存的旧图 `release()` 掉：

```lua
-- core/util.lua：统一的释放函数（所有清缓存的地方都走它，不能只置 nil）
local function qr_image_release()
  local img = env.QR_CACHE_IMG
  env.QR_CACHE_IMG, env.QR_CACHE_TEXT = nil, nil
  if img ~= nil then pcall(function() img:release() end) end
end
env.f.qr_image_release = qr_image_release

-- ui/draw_input.lua：生成新图前先释放旧图
local function phone_qr_image(ctx, side)
  local txt = Ble.qr_text()
  if not txt then env.f.qr_image_release() return nil end
  local want = side or 200
  local key = txt .. "@" .. tostring(want)
  if env.QR_CACHE_IMG ~= nil and env.QR_CACHE_TEXT == key then return env.QR_CACHE_IMG end
  env.f.qr_image_release()                     -- ← 关键：旧图先释放，最多同时只占 1 张
  local img = nil
  pcall(function() img = ctx.qr:encode(txt, { size = want, ecc = "medium" }) end)
  env.QR_CACHE_IMG, env.QR_CACHE_TEXT = img, img and key or nil
  return img
end
```

所有清缓存的散点（离开页面、切回手动、换框重扫、过期重试、on_leave）统一改为调用
`env.f.qr_image_release()`，保证**任何路径下旧图都被真正释放**，不再有裸 `env.QR_CACHE_IMG, env.QR_CACHE_TEXT = nil, nil` 的写法。

#### 通用规则

- 凡是 `:encode` / `:decode` / `:cover` / `:icon` 返回的**运行时图像**，都要按会话上限（8 张 / 524288 字节）管理：
  一个界面同时显示的图只取当前需要的，**换图先 release 旧的**；
- 缓存**变量**置 nil 不等于释放**图像资源**；图像必须显式调 `release()`；
- 加缓存的本意是省重复生成，但如果忘了释放，缓存本身就成了资源泄漏源。

#### 验证

预览环境没有蓝牙，无法靠跑预览验证 8 张上限（扫码页固定在"无蓝牙"分支，不会真正 `encode`）。
真机验证：进扫码页 → 在名称/密钥框之间**连续来回切换 15 次以上**，每次都应出现二维码，
不再在第 9 次后消失；再触发 5 分钟过期换新码，每次新码也应正常出图。

---

### 验证

#### 预览环境能验证什么

- 扫码页能进入、布局完整、来回切框不崩；
- 无蓝牙时正确显示 `phone.noble` 提示 + 默认码 `XTINPUT:1:A7F3`（`phone.qrdefault`）；
- 手动／扫码模式切换、取消／保存按钮可用；
- 全局回归：主页、设置页、密钥库、访问密码页、自检页均正常。

#### 预览环境验不了什么

Studio 预览**不支持 BLE**（`ctx.ble` 恒为 `nil`），所以：

- 广播是否真的发出、手机能否扫到；
- `busy` 重试是否在真机上按 80 ms 节奏走完；
- 分包接收、`OK` 回执、配对码 5 分钟过期。

这些必须装到真机，配合「墨水屏输入」手机 App 验证。



---

### 经验教训

1. **`pcall` 会掩盖所有 bug。**
   容错是为了不崩，不是为了不出声。关键路径（启动广播、生成二维码、写文件）的失败至少要记一条日志，
   否则重构错误可以潜伏很久，表现为「功能悄悄不工作」而不是「崩溃报错」。

2. **拆分重构后必须按「功能」回归，不能只按「页面」回归。**
   主页、设置页都正常，不代表扫码、蓝牙、密码摘要正常 —— 它们藏在子页面和工具函数里。
   拆分后应列一份功能清单逐项点一遍：出码、扫码、置顶、删除、刷新、密码、自检、导入。

3. **跨模块引用要机器核对，不要靠肉眼。**
   拆分后至少有 131 处 `env.f.xxx` 调用，人眼不可能全部核对。用脚本做「引用 vs 注册」配平检查，一次就能扫干净。

4. **同名变量写两种作用域是最高危的笔误。**
   `X` 与 `env.X` 长得像、都不报错、结果完全不同。批量改写时统一加/去前缀必须用词法安全的脚本，不能全局替换。

5. **不要把「暂时没就绪」当成「失败」。**
   蓝牙、网络、文件句柄都有释放延迟。这类异步资源要设计成「保留现场 + 快速重试」的中间态，
   而不是「清零 + 判死 + 从头再来」。判死会让一次抖动演变成永久故障。

6. **界面的显示条件应绑定数据状态，而不是流程状态。**
   「有没有码」看 `qr_text() ~= nil`，不要看「处于哪个阶段」。流程状态只增中间态，数据状态才是事实。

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
