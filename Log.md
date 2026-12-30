# 开发记录

## 2026-12-30 · Android 1.11.0（30）微信红包与转账识别，合并编辑页改版

- 原因：微信发红包没有独立结果页，返回的聊天页又没有金额，此前识别不到。升级或系统回收后，通知监听可能停在「已开启」但没有运行。
- 改动：
  - `AutoBookkeepingService.kt`、`PaymentApps.kt`：点「塞钱进红包」后的过渡窗口出现时，把金额画面压缩暂存在内存，不落盘、不上传。经过收银台并返回聊天页后才交给视觉 AI，取消付款则丢弃，检测到密码框不截图。识别微信 Kinda 支付容器，`notificationTimeout` 改为 0，避免漏掉很短的窗口切换。
  - `VisionFlowPromoter`：确认走完付款流程且只有一笔有效草稿时才升为已付，补齐红包、转账的默认商户和分类。
  - `Integration.kt`：识图提示词把红包、转账填写页判为待支付，解析支持默认商户。
  - `AutoBookkeeping.kt`、`AutoBookkeepingSettings.kt`、`RootActivity.kt`：回到前台时请求系统重新绑定通知监听，设置页增加后台保活入口，排查日志显示更多条。
- 验证：21 项单元测试通过，覆盖窗口分类、状态升级和默认商户。窗口时序没有自动化测试。未做：30 版真机发红包、转账和取消付款。
- 已知风险：流程依赖微信窗口类名，微信改版后可能失效。填写页弹出普通对话框也会被当作进入收银台，若关闭后系统没有上报填写页窗口就直接返回聊天，可能误判为已付。

## 2026-12-30 · iOS 1.11.0（34）与 Android 1.11.0（29）编辑页改版

- 原因：顶部四个类型标签像页面导航，容易误触，也没有含义说明；换类型后分类不变，「收入」可以带着「餐饮」保存。备注填写后没有标签，长商家名被挤到第二行并截断。
- 改动（两端一致）：
  - 金额卡片随分类变色，没选分类时随类型。类型改为金额卡片上的下拉菜单，每项带图标和说明。常用分类（最多 9 个，正在用的一定在内）直接在页面点选，「全部」打开原分类面板。商家、时间、备注合为一张卡片，标签常驻。
  - `Editor.change` / `EditorModel.change(to:)`：换类型时清掉不适用的分类，换回来还原。支出与退款共用分类（`Kind.sharing`）。保存、冲突和数据格式不变。
  - iOS 商家名编辑时保持单行输入，失焦后换行显示。不要改回纵向 `TextField` 加拦截换行：拼音组字时按回车会清空整段文字。
  - 分类格子（`CategoryCell`）由编辑页和分类面板共用；安卓移除不再使用的 `FormRow`、`FormField`、`FormPick`。
- 验证：Android 20 项单元测试在干净检出上通过，新增 `categoryFollowsKind`。iPhone 17 模拟器与 API 35 模拟器连接临时演示账本，实看浅色、深色、放大字号、类型来回切换、漏选分类报错、长商家名和新增保存。独立复审一次，确认的问题已修。未做：真机、公司账本、待收款画面、窄屏 iPhone。
- 未含：安卓微信红包识别与通知重绑，见上一条 1.11.0（30）。

## 2026-12-30 · Android 1.11.0（24）发红包与银行动账识别补齐、官网 2 步灵动岛更新

- 原因：微信发红包从发起页弹出收银台后直接退回聊天页，不经过独立结果页；通知门禁也缺少「红包 / 零钱」与主流银行官方 App 动账覆盖；官网 `#auto` 区域与下载模板仍为旧版 3 步说明。
- 改动：
  - `android-native/`（`versionCode` `23 → 24`，保持 `1.11.0`）：在 `PaymentApps.kt` 与 `AutoBookkeepingService.kt` 新增微信发红包/转账三段状态机（发起页 → 收银台/确认弹窗或仅布尔值 `isPassword` → 返回聊天页），仅拉起过收银台/确认框才触发一次截屏交视觉 AI（取消绝不误截私聊）；`NotificationGate` 补入 `微信零钱` / `零钱通` 标题、`红包|发出|扣费|零钱|动账|消费提醒|交易提醒` 信号及主流银行 App 包名（共用默认关闭的「银行动账短信与通知」开关，继续严拦私聊、多行摘要、领红包、红包雨与验证码）；`AutoBookkeeping.kt` 与 `AutoBookkeepingSettings.kt` 新增仅存内存的最近 12 条排查日志（不含文字/商户/金额，退出即清空）；`AISettingsAndVisionTest.kt` 补充相应回归测试。
  - 官网说明与快捷指令下载包同步升级至 2 步后台 `LiveActivityIntent` 灵动岛版本（详情与回滚点见私有运维仓日志）。
- 验证：19 项 Android 单元测试（`AISettingsAndVisionTest` 7、`LedgerTest` 10、`ServerPolicyTest` 2）通过；`deploy/build-android.sh` 与 `deploy/check_packages.py` 签名及无凭据包检通过（`out/money-compose.apk`，2.2 MB）。安卓测试机当前未在线连接，待上线后增量覆盖安装并实测。

## 2026-12-29 · 视觉识图内存直传提速、iOS 1.11.0（32）2 步灵动岛快记与 App 内液态玻璃浮卡

- 原因：此前官方站视觉识图需经云对象存储双程中转，额外增加约 7–8 秒往返耗时；同时 iOS 固定半屏弹窗底部留白冗余、触发快捷指令需切出当前支付 App，且本地临时截图缺乏硬性上限与孤儿清理兜底。
- 改动：
  - 服务端官方视觉链路升级为短图内存直传并透传实际命中模型名（详情与回滚点见私有运维仓日志），彻底省去临时截图云存储上传与回拉；同时将截屏压缩收紧至 `768px / 280 KB`（高熵兜底至 `512px`）。
  - `ios-native/`（`1.11.0 (32)`）：
    - `quick_template.py`、`Sources/QuickCaptureRunner.swift`、`Shared/QuickCaptureIntents.swift`、`Shared/PaymentActivity.swift`、`Island/PaymentWidget.swift`：快捷指令精简为 2 步后台 `LiveActivityIntent`（截屏 → `AI 识图记账`，全程不切出微信/支付宝），触发即亮灵动岛，识别后展开显示金额、商户、分类与真实模型名，支持点灵动岛直达编辑页以及岛内一键「撤回 / 仍记一笔 / 确认记账」，实时活动关闭时自动降级为脱敏本地通知。
    - `Sources/QuickCaptureSheet.swift`、`Sources/MoneyApp.swift`、`Sources/Store.swift`、`Sources/Integration.swift`、`Sources/API.swift`：将 App 内识图弹窗改版为自适应高度的液态玻璃浮卡（整张结果卡可点进编辑、支持一键撤回），落账与进编辑改为零阻塞内存更新，并修复冷启动深链与通知缓冲。
    - `Sources/CaptureCache.swift`：新增受限本地临时缓存（仅保存需二次确认的待付/退款/核对/重复草稿，`invalid` 页面绝不落盘；硬上限 10 条 / 1.5 MB / 24 小时并严格 FIFO 淘汰；启动/回前台按入目录时间清扫 `Documents/Inbox` 孤儿截图，登出/切站清空）。
    - 独立代码复审发现并全部修复 17 项缺陷（含跨账号上下文绑定与会话作废、锁屏/手表/通知脱敏、后台任务 Watchdog 保护、409 重复确认精确时间戳保留、锁屏钥匙串鉴权策略等）。
- 验证：122 项服务端与交付回归、54 项 AI 服务内联图单测与 Ruff 全部通过；公网 HTTPS 合成收据端到端实测降至约 0.99 秒且云存储零新增文件；iOS `1.11.0 (32)` 签名、AppIntents 元数据校验、无凭据包检及测试机原地保数据覆盖安装通过。

## 2026-12-29 · iOS 1.11.0（31）重做快记识图半屏 UI 与服务端 503 自动回退

- 原因：原 iOS `QuickCaptureSheet` 默认全屏弹出留白过大且嵌套双层卡片，文案冗余；服务端调用元知 AI 建流前遇 `503` 未自动回退下一模型。
- 改动：
  - `ios-native/Sources/QuickCaptureSheet.swift`（`1.11.0 (31)`）：改用紧凑半屏弹窗（`presentationDetents` 自适应 316pt / medium / large + 拖拽条），去除套娃边框与冗余提示，以大衬线金额与商户作为主焦点、右上角小缩略图点缀，并修复带秒日期时间截取。
  - 服务端元知 AI 链路补齐 503 错误映射与建流前自动回退（详情与运维成本表记录见私有运维仓日志）。
- 验证：69 项 `origo_chat` / `primary` 回归与 Ruff 通过；公网 HTTPS 端到端实测合成收据识图 200 通过且无生产流水写入；iOS `1.11.0 (31)` 签名、无凭据包检及测试机原地覆盖安装并拉起通过。

## 2026-12-29 · 发布 GitHub Release v1.11.0 并补充 README 下载入口

- 原因：Android 1.11.0 (23) 正式 APK 已上传至 GitHub Releases，需同步把直接下载与 Release 校验链接补到项目 README 与 Android 说明页。
- 改动：更新 `README.md` 与 `android-native/README.md`，将 Android 安装入口由「目前需从源码构建」替换为 `v1.11.0` APK 下载与 Release 校验说明链接。
- 验证：已核实 GitHub Release `v1.11.0` 资产与链接可访问（APK 2.2 MB，SHA-256 与校验文件一致）。

## 2026-12-29 · Android 1.11.0（22 → 23）纯视觉 AI 识图、高自由度模型设置与全端 UI 统一

- 原因：旧版 Android 依赖 ML Kit 本地中文 OCR 与硬编码正则（`PaymentParser` / `NotificationParser`），泛化能力差且包体偏大；模型配置仅支持单一自定义连接；同时设置二级页与年账单/统计页沿用旧静态顶栏与滚动外底栏裁切，与总览/明细的悬浮渐进模糊顶栏和边到边滚穿玻璃底栏不统一。
- 改动：
  - 移除 ML Kit 中文 OCR 依赖与本地正则解析器（删除 `PaymentParser.kt`、`NotificationParser.kt` 及旧单测），全链路切换为纯多模态视觉 AI 识图（1024px / 450 KB 白底 JPEG）。
  - `Integration.kt`、`AISettingsScreen.kt`、`Api.kt`、`ImportSettings.kt`、`ServiceScreen.kt`：实现 v2 高自由度模型配置（平滑迁移旧 v1 配置），支持「合并 / 识图与对话分开设置」、官方元知 AI 实时积分与选模（严格仅官方站 + 元知账号可见，自建站隔离）、无限自定义 OpenAI 兼容 API（AndroidKeyStore AES-GCM 加密保存、拉取 `/models`、逐条测试）、自由排序与 `402/429/401/403/5xx`/超时自动回退。
  - `ChatScreen.kt`、`QuickCaptureSheet.kt`、`AutoBookkeepingService.kt`、`AutoBookkeepingOverlay.kt`、`AutoBookkeepingNotificationService.kt`、`QuickCaptureTileService.kt`、`PaymentApps.kt`：对话传图、系统「分享截图 → 记元」、Android 11+ 无障碍纯视觉截屏（下拉「记元识图」磁贴 + 支付应用可拖动边缘浮标 + 支付结果页自动截屏）及可选通知 AI 均走同一套模型回退链；单笔已付支持可选自动入账并弹卡片随时修改，待支付与退款永不自动入账；独立复审并修复 13 项竞态、通知私聊/群组摘要隐私门禁与 JSON `null` 等缺陷。
  - `Theme.kt`、`OverviewScreen.kt`、`ImportSettings.kt`、`Year.kt`、`StatsScreen.kt`、`ChatScreen.kt`（`1.11.0 (23)`）：提炼共享 `FloatingBarViewport` 与 `SubPageBar`，全应用统一固定悬浮顶栏 + Android 12+ `mochiProgressiveBlur` 顶部渐进模糊与滚动羽化，并将底部留白移入滚动容器内部，使所有页面均实现边到边从玻璃底栏背后自然滚过。详见 [android-native/Log.md](android-native/Log.md)。
- 验证：19 项 JVM 单测通过，Release R8/v2/v3 签名包体缩至 2.2 MB，校验无 ML Kit/OCR 残留与个人凭据泄漏，Manifest 服务与 `canTakeScreenshot=true` 正常；Android 测试机原地覆盖至 `1.11.0 (23)` 并实拍验证设置、自动记账与 AI 模型页顶部渐进模糊与底部 edge-to-edge 穿玻璃底栏效果正常。真机开启无障碍后的实屏支付流程待进一步验收。

## 2026-12-29 · iOS 1.11.0 高自由度 AI 模型设置与 3 步纯视觉 AI 快记（本地待部署与推送）

- 原因：旧版快捷指令与对话传图依赖本地文字提取（OCR）和硬规则，配置繁琐且识别泛化差；需要改为全链路多模态视觉 AI 识图，并提供高自由度的多模型配置、合并/分开设置、自由排序与无额度自动回退。
- 改动：
  - `ios-native/Sources/Integration.swift` & `AISettingsView.swift`：彻底移除本地 Vision OCR 与「手机识图」本地规则分支，新增 `AIModelSettings` / `AIProvider` 渠道池与有序自动回退引擎；支持「合并设置 / 识图与对话分开设置」、官方服务器元知 AI 默认首位并查询实时积分与允许模型（自建站不展示元知 AI）、自定义多 OpenAI 兼容 API（本机钥匙串加密保存、拉取 `/models`、连通性测试）、拖拽/上下文排序，以及 `402/429/401/403/5xx`/超时自动回退。
  - `ios-native/Sources/QuickCaptureSheet.swift`、`AutomationView.swift`、`MoneyApp.swift`、`Store.swift`、`ios-native/quick_template.py`：移除 `PaymentParser.swift` 与 `ShortcutIntent.swift`；快捷指令精简为 3 个 iOS 内置动作（截屏 → 转换 JPEG → 在记元中打开），零配对码、零密钥文件、零 OCR 正则，官方与自建通用；收到截图弹出 `QuickCaptureSheet` 实时展示命中模型与回退提示，支持单笔已付款自动入账与一键手动修改。
  - 独立复审修复 17 项缺陷（含换地址未换 Key 提前防泄露、旧版配置稳定迁移 ID、`unavailable` 防覆写钥匙串、双 sheet 串行切换与个人账本强校验、移除 `WFOpenInAppIdentifier` 避免苹果迁移覆写 `WFSelectedApp`、多笔 409 重复返回列表、Inbox 临时截图在未登录态也立即清理、异常过滤草稿强制降级人工核对等）。
- 验证：291 项后端与交付单测全部通过，iOS 27.2 模拟器实测 3 步快捷指令 4 个内置动作全部解析、零未知操作；Release `1.11.0 (29)` 编译签名与无凭据包检通过。尚未将服务端新视觉接口上线至生产，也尚未在真机实测端到端截屏识图。

## 2026-12-28 · iOS 1.9.7 原生 AppIntents 截图记账与 3 步引导（本地待推送）

- 原因：旧版快捷指令页堆砌专用码、本机编号、记账地址和长列表，冗余难懂；同时需要支持闪购/电商订单详情页、AI 兜底识别及结果弹窗一键跳转修改。
- 改动：iOS 升至 1.9.7（23），彻底移除客户端旧版专用码 UI 与接口（`ShortcutAction`/`ShortcutSheet`/`shortcutURL`/`shortcutStatus`/`changeShortcut`），将「设置 → 快捷指令」重做为每次只做一件事的 3 步引导（开启结果通知 → 保存并添加「付款记账」模板 → 绑定轻点背面），完成后切为极简状态页。底层保留原生 `AppIntents`（「截图记账」）、闪购/电商订单解析、AI 兜底、跨 XPC 深浅色结果卡片（`ShowsSnippetView`）及点击卡片/通知直达流水 `EditorView`。
- 结果：24 项 Swift `PaymentParser` 回归、5 项交付单测、iOS 27.2 模拟器 `linkd` 与快捷指令导入验证、Release 1.9.7（23）编译签名与包体无凭据检查通过；iOS 测试机原地覆盖安装并拉起运行（`1.9.7 (23)`，Documents 快照一致保数据）。注：原生 `POST /api/entries` 记入的来源目前显示为「手动」。

## 2026-12-28 · 智能体授权页与授权弹窗改版

- 原因：`.field input` 的文本框样式误套到勾选框，授权页和设置里的授权弹窗都被拉成长条。授权页没有内嵌图标，下拉箭头不显示。
- 改动：文本框样式排除勾选框。授权页改为连接双方标识、带图标的三种方式、列表式范围和权限开关，操作按钮固定在底部。设置里的授权弹窗改用同一组件 `web/grant.js`，权限联动、预设和校验只留一份，去掉重复的“权限预设”下拉，仍默认本月只读。授权参数和服务端不变。
- 验证：隔离演示库走通日常、只读、自定义、拒绝和无效客户端，提交内容与界面一致，弹窗另走通空密码、错密码、无效年份和三种方案。320、390、1100 宽度深浅色已实看，网页检查和 127 项测试通过。未测 Safari 和真实智能体。

## 2026-12-28 · 说明 Android 识图组件的统计

- 原因：ML Kit 会向谷歌发送诊断和使用统计，条款要求告知用户，原说明只写了本机识图。
- 改动：Android 说明列出发送内容与不发送内容，附谷歌官方链接。应用内提示尚未加入。
- 验证：内容对照谷歌数据披露说明和服务条款，未抓包核实。

## 2026-12-28 · 采用 AGPL-3.0

- 原因：仓库公开但没有许可证，他人无权使用、修改或分享。
- 改动：全仓库采用 `AGPL-3.0-only`，正文取自 GNU 官网。依据第 7 条补充 Google ML Kit 及其依赖的分发例外，并保留名称和标志。新增品牌使用说明和贡献说明，贡献者授权官方服务与应用商店版本使用其代码。
- 验证：LICENSE 与 GNU 官网、GitHub 模板的正文一致，文档链接有效，依赖锁文件无变化。文本未经律师审阅。

## 2026-12-28 · 三端合并为一个仓库

- 原因：服务端、iOS、Android 分在三个公开仓库，点星、提问题和下载没有统一入口。
- 改动：两个客户端连同提交历史并入 `ios-native/` 和 `android-native/`，来源为 origo-money-ios 23979c0（1.9.1）、origo-money-android 2a54e95（1.9.3）。说明文档改为仓库内链接，首页增加手机安装入口。服务端位置和自建命令不变，私有运维仓库不并入。
- 验证：两端目录与来源提交逐文件一致，文档无断链。iOS 模拟器 Debug 构建、Android Debug 构建与 12 项单测、服务端 59 项测试和两套网页界面测试均在合并后的目录通过。未重新运行 Docker 双实例检查。
- 恢复：原仓库的提交在合并历史中完整保留，可用 `git log -- ios-native` 和两次合并提交的第二父提交找回。


## 2026-12-28 · 设置页改版与网页截图更新

- 原因：设置页只有文字和分割线，没有图标和层次。文档截图仍是旧界面。
- 改动：设置和成员管理改为带彩色图标、头像的分组卡片，宽屏分两栏。导入步骤改为卡片，预览流水显示分类图标，弹窗内的下拉框统一样式。文档的四张网页截图和封面用演示数据重拍，同步更正入口名称。
- 修复：触屏点账本菜单外面时不再误触底下的内容，账本列表读取失败可直接重试，换账本后清除上一个账本的导出错误。
- 验证：check_ui.py、check_account_ui.py（含图标与触屏回归）和 121 项后端测试通过，320 至 1600 宽无横向溢出，已独立复审。未测 Safari、Firefox 和真机。

## 2026-12-28 · 网页账本改版

- 原因：总览没有主次，账本切换和年账单占了首屏，明细一屏只有 7 笔左右，配色与新官网脱节。
- 总览以陶土色卡片突出当月净支出，新增与上月对照的累计支出图，分类和大额支出带图标，日历按当月名次分深浅。明细改为日期在左的紧凑表格，手机筛选收进一个按钮。导入页补上账单导出步骤，设置、年账单、登录页和深色模式一并重做。沿用原生 JS，不增加构建步骤。
- 账本切换移到侧栏，各页可用。编辑或导入未完成时仍会拦截，切换后设置页的授权与说明一起刷新。换账本由居中弹窗改为贴着按钮的下拉菜单，重命名和新建也在菜单内完成。
- 独立复审未发现写错账本的问题。已修设置页残留、错误提示错位、今天日期对比度，以及 1200 像素宽打开编辑面板时金额被裁切。
- 网页流水、账号两套界面测试和后端 121 项测试通过，新增设置页换账本的回归。320 至 1440 像素宽未见横向溢出。未测 Safari、Firefox、真机和元知账号登录。支付宝导出路径未找到权威说明，需在手机上核对。
- 已发布到官方站，版本、验证与回退见私有运维仓库日志。截图更新见上一条。

## 2026-12-28 · 自建服务独立交付

- 原有工程混放试验客户端、生产脚本和服务代码。现按同源网页与后端、Android、iOS、官方运维分开维护，旧工程和实例日志保留在本机受限归档。
- 自建默认本地认证，运行入口拒绝连接官方迁移库。移除独立元知路由，快捷指令分类必须显式指定 HTTPS 地址。不同端口的本地测试不再覆盖对方的会话 Cookie，部署仍须按域名隔离。
- Docker 使用非特权进程、只读根目录、独立数据卷，限制构建上下文。部署、备份、恢复和切站步骤见 [SelfHost.md](SelfHost.md)。
- 独立复审核对官方入口、自建隔离、凭据读取失败与切站流程。后端和官方适配器共 121 项测试通过，网页流水、导入、账号、授权回归通过。已用两组临时 Docker 项目检验首次设置、同名账号隔离、失效令牌和容器重建，备份在新卷恢复并通过 SQLite quick_check 和 foreign_key_check。
- 本次不涉及公开发布、许可证授予、生产迁移或收费。真实供应商调用、公开域名 HTTPS 与异机恢复未测。

## 2026-12-28 · 从首页到第一笔账

- 将长 README 拆成首页、日常使用、换站与模型、账号与自动化、本机开发，保留接口和自建运维入口。三端图来自模拟器和浏览器中的合成账本，另附可复现的 CSV。
- 实测对话拆分相机支出与旧机待收款，保存后收入不变。示例 CSV 解析出 3 笔共 101 元。额外加入与手记相差一分钟的 59 元电影票，网页默认跳过，勾选和取消后待导入笔数依次为 4、3。
- 复审修正按账本导出、付款指令写入范围、官方默认模型和导入异常说明。三仓 9 份文档在 390 和 1000 像素宽的本地预览中检查了链接、图片和页面宽度。Compose 配置及账本、助手的 31 项回归通过。
- 此次仅更新文档和展示图，未发版、未变更可见性或许可证。未调用真实模型或登录生产。若流程变化，先用临时账号更新对应步骤和截图，旧版可从 Git 历史恢复。

## 2026-12-28 · 准备公开源码

- 设备更名和二手交易测试使用独立虚构设备、商品与金额。以审查过的文件建立独立公开历史，未包含自用账本、交付凭据、部署仓库或本地配置。
- 59 项服务端测试和两份修改文件的 Ruff 检查通过。发布范围只包括源码和示例，不包含用户数据，也不改变授权条款。

## 2026-12-28 · 退款详情、付款模板和安卓分享

- 旧识别将带退款的付款详情一律归入「未确认付款成功」。快捷指令现只对明确、已完成的一笔退款回显原付、已退和净额，绝不从退款详情自动记入。手机识图只在退款区有对应日期且支付时间、金额可核对时给出两笔待确认草稿。冲突、多次退款或时间不明需要核对。修正中文付款日期，保留同额近时防重。
- iOS 官方模板只需一次粘贴，配置码附设备编号，仅快捷指令可解析，设备归属在写入事务核验。原有专用码和自建配置仍有效。Android 接受单张 content 图片分享，用户发送后走本机识字和账本规则，重试同样不使用外部模型，分享消息和识别回复不进入模型上下文。未开无障碍或后台监听。
- 完整 Python 回归 123 项通过，复审收紧退款时间与金额后定向复测 59 项通过。Ruff 通过。SwiftUI 与 Compose 正式构建、签名及模板检查通过。两台手机覆盖安装并回读 1.9.4 (19)，未卸载。iOS Documents 快照核对、Android 安装时间与图片和账单分享路由通过。iOS 使用模拟状态预览初始页，未在个人账号重新配置，未验证真机完整 OCR、安卓分享后实际画面或物理背敲。未发布新 TestFlight 构建。

## 2026-12-28 · 安卓无障碍自动记账（1.9.5）

- 原因：安卓侧需减少付款后的手动操作步骤。服务端无需改动，直接复用 `/api/entries` 幂等与重复确认机制。
- 改动：安卓端新增默认关闭的无障碍自动记账服务（9 个支付应用白名单，本机识别付款成功和单笔已完成退款详情，`TYPE_ACCESSIBILITY_OVERLAY` 弹出确认卡片，点按后才入账）及「设置 → 自动记账」页；独立复审后补齐拆分金额折叠、显式 0 元拦截、会话纪元防串号、锁屏/熄屏即撤、无障碍事件零 KeyStore 解密开销及卡片阴影/无障碍热区细节。详见 [android-native/Log.md](android-native/Log.md)。
- 结果：25 项安卓单测、模拟器本地演示端到端与深浅色实拍、Release R8/v2/v3 签名与无凭据/XML 白名单校验通过。Android 测试机原地覆盖至 1.9.5 (20)，数据保留，冷启动无崩溃。真实支付 App 页面（微信/支付宝等）和 Android 13+「受限制的设置」授权流程待实机验证。

## 2026-12-28 · 安卓双通道自动记账优化（1.9.6）与官网快捷指令指南

- 原因：真机实测微信发红包不会停留「支付成功」页，旧版还存在防抖饿死、容器 `contentDescription` 漏采与误杀词；同时官网缺少 iPhone 快捷指令与 Android 自动记账配置说明。
- 改动：Android 升级至 1.9.6（21），优化无障碍节流/采集/红包与转账识别并新增可选通知监听通道（微信精确标题白名单、银行短信默认关闭且屏蔽校验码、锁屏回退通知脱敏），详见 [android-native/Log.md](android-native/Log.md)。同步更新 [docs/account.md](docs/account.md)、[android-native/README.md](android-native/README.md)，并在私有运维工程 `deploy/site-src/` 为官网新增 `#auto` 分段配置指南与 `#help` 常见问题。
- 结果：30 项安卓单测、Release 1.9.6（21）签名校验与 Android 测试机原地覆盖安装（数据保留、冷启动无崩溃）通过；官网 `pnpm build`、严格 CSP 预渲染、桌面 1360px 与移动 390px 无溢出及独立复审通过，已发布至正式官网 `https://money.origo.xin/#auto`（公网 `verify_site.py` 与浏览器验收通过，后端与数据未触碰，详情见私有运维仓库日志）。

## 2026-12-28 · MCP 与 Agent REST API 全功能升级（服务端与三端）

- 原因：原有 MCP 与 Agent API 仅限单账本单月、不支持新增/删除/搜索/年度与分类统计/待收款确认，且 REST 缺少单笔更新端点，无法满足日常智能体记账与完整对账需求。
- 改动：
  - 服务端（`agent_api.py`、`money_mcp.py`、`server.py`）：`agent_keys` 无损新增 `all_books`、`can_create`、`can_delete`、`can_read_notes`，时间范围扩展支持 `YYYY-MM` / `YYYY` / `all`，有效期支持 1–8760 小时。MCP 扩展至 13 个动态按权暴露工具（`get_scope`、`month_summary`、`year_summary`、`list_entries`、`get_entry`、`list_categories`、`list_receivables`、`create_entry`、`create_entries`、`categorize_entries`、`update_entry`、`settle_receivable`、`delete_entry`），REST `/api/agent/v1` 与 OpenAPI schema 实现一一对应；写操作默认预览（`commit=false`）、支持 `request_id` 幂等与 60 秒近时同额防重、`source='agent'` 不污染快捷指令分类学习。
  - 三端与文档：Web（`web/account.js`、`web/forms.js`、`web/model.js`、`web/styles.css`）、iOS（`API.swift`、`AutomationView.swift`、`Ledger.swift`）、Android（`Api.kt`、`McpSettings.kt`、`Ledger.kt`）同步升级授权 UI、来源标签「智能体」及 `Day.monthName` 边界兜底；更新 `AgentAPI.md`、`docs/account.md`、`contract.md`。
  - 独立复审后修复：补齐 `settle_receivable` 的 `can_read_notes` 权限校验、`_find_duplicates` 叠加令牌时间范围与区分普通转账/待收款、批内防重改为纯 `timedelta` 避免极值日期 500、待收款拼接前缀后 500 字上限校验、MCP `arguments: null` 兼容、Web 月份严格正则及移动端只读+备注提示文案。
- 结果：Python 126 项测试与 Ruff 通过；Playwright `check_account_ui.py`（含全账本全时段权限授权回归）与 `check_ui.py` 通过；Android `:app:testDebugUnitTest` 与 `:app:compileDebugKotlin` 通过；iOS 模拟器 Debug 构建通过。未发布生产服务端或真机安装包（升级时需先升服务端再升客户端，签发 `all`/`YYYY` 授权前确保旧版 iOS 已升级）。

## 2026-12-28 · MCP OAuth 2.1 一键登录与简化授权页

- 原因：手动接入 MCP 需填写多项范围/权限、输入密码、复制地址与令牌并手拼 `Bearer ` 前缀，门槛偏高。
- 改动：
  - 新增 `oauth_mcp.py` 并在 `agent_api.py` 挂载，实现标准 MCP OAuth 2.1（PKCE S256）：RFC 9728（`/.well-known/oauth-protected-resource` 与 `/api/agent/v1/mcp` 子路径）、RFC 8414（`/.well-known/oauth-authorization-server`）、动态客户端注册（`POST /oauth/register`）、授权同意页（`GET /oauth/authorize` + `web/oauth.html` + `web/oauth.js` + `POST /api/oauth/approve`）、单次消费令牌换取（`POST /oauth/token`，直接签发并纳入 `agent_keys` 统一撤销管理）与 RFC 7009 撤销（`POST /oauth/revoke`）；`server.py` 的 `failure()` 保留 `WWW-Authenticate` 响应头。
  - `agent_api.py` 同时兼容裸传 `Authorization: money_agent_...`（`HTTPBearer(auto_error=False)`）；网页「设置 → 智能体」弹窗精简为「本月只读 / 日常记账 / 自定义」三档，并增加一键「复制 Bearer 头」。同步更新 `AgentAPI.md` 与 `deploy/stage.sh`。
  - 独立安全复审后修复：`redirect_uri` 拒绝反斜杠与 userinfo 防 WHATWG/urlsplit 解析差异开放重定向、RFC 8252 loopback 端口重连兼容、新增 `revoke_oauth_codes` 触发器在改密/停用时撤销挂起码、流式 16 KiB 请求体硬限、`Host` 头合法性校验及 `web/oauth.js` 自建站登录入口与 401 回退处理。
- 结果：Python 127 项单测与 Ruff 通过，Playwright `check_account_ui.py` 与 `check_ui.py` 通过；已作为 `20261228-200738` 上线至 `money.origo.xin`，公网 OAuth 2.1 发现端点与网页资源校验通过。

## 2026-12-29 · iPhone 快记使用受限的订单识别模型

- 旧系统模板要求店名、合计和固定行序同时匹配，外卖订单容易在调用前被拒绝。官方模板改为系统截屏、提取文字、过滤隐私和提交。服务端限定用户、模型和调用速率，模型识别后核实状态、金额与商户。待支付不入账，明确单笔付款直接记，其余可确认的订单使用一次性短期草稿。
- 配对随设备会话撤销，订单号仅存分用户摘要，沿用同额近期核对。提交后推送，点开核对设备、账本和记录归属。审查后补充了过滤前状态否决、多金额冲突、金额来源校验和事务内消费确认凭据。
- 回归 297 项通过。两张同单不同位置的原图经本机 Vision、模板模拟及真实模型识别，均为待支付，隔离库无流水。模拟外卖需确认后才保存，模拟成功凭证自动入账。线上未写测试账。设备端替换指令后的背面双击仍待本人验收。

## 2026-12-29 · 快记请求校验与 iOS 文字传递

- 现场通知来自通用请求校验，指定时段的开放平台用量未显示调用。旧版未保留请求字段日志，无法断言具体无效字段。新版只提交一项订单文字，兼容旧版请求标识和多行文本。服务器缺省按设备授权、完整内容和分钟生成幂等标识，保留同额、同单核对。空文字不调用模型。只记录快记校验阶段与模型开始、结束，不记录正文和授权内容。
- 原图经本机 Vision、模板回放、真实模型后进入确认，取消未新增流水。用系统正则和服务端清洗串联核验，收货地址、联系方式及单号未进入模型。模拟器不具备真机系统 OCR 环境，仍需本人替换系统指令验证。308 项测试通过。

## 2026-12-29 · 纯视觉 AI 记账、高自由度模型设置与 iOS 1.11.0（29）TestFlight

- 原因：本机 OCR 提取文字加固定正则对复杂账单与外卖页误判频发，且旧版快捷指令依赖配对与 AppIntents 容易出现「未知操作」；同时用户需要在官方元知 AI 与自定义 OpenAI 兼容接口间自由排序、合并/分开配置识图与对话模型，并在额度耗尽或异常时自动回退。
- 改动：
  - iOS（`1.11.0 (29)`）：新增 `AISettingsView.swift`（合并/分开模式、元知 AI 实时积分与模型选择、无限自定义接口、远端 `/models` 拉取、连接测试、原生拖拽排序与自动回退引擎）与 `QuickCaptureSheet.swift`（纯视觉 AI 识图确认页，支持单笔已付自动记账与一键修改、409 防重恢复与待收款）；重构 `AutomationView.swift` 与 `quick_template.py` 为 3 步系统内置快捷指令（截屏 → 转 JPEG → 用记元打开），删除 `PaymentParser.swift`、`ShortcutIntent.swift`、旧版专用码及全部本机 Vision OCR 代码；`ChatView.swift` 发图直连当前识图模型链路。
  - 官方服务端：切换至 `deploy.hosted:create_app` 并上线 `GET /api/ai/origo/status`、`POST /api/ai/origo/vision` 及支持直传图片与指定模型的 `POST /api/assistant/origo`（按登录用户本人 `core_access` 扣减元知 AI 额度，不经过本地文字提取）。
- 结果：291 项服务端与交付回归通过、独立复审 17 项缺陷全部修复；正式服务端已发布上线并完成公网只读校验；iOS `1.11.0 (29)` 已归档上传至 App Store Connect，内部测试即时可装，公开测试组已提交 Beta 审核。Android 同步改造待下一轮跟进。
- 后续修复（`20261229-183916`）：修复官方服务端调用元知 AI 未关思考模式导致 1024 上限被空耗、正文 0 字必败的问题，改为强制 `reasoning="off"` + `glm-5-3-flash → smart → auto` 建流前自动回退、同机回环与 R2 持久连接池、并发建会话、后台清理及数字/负号金额 JSON 规整；299 项回归与独立复审通过，上线后经公网演示账号端到端实测状态（182ms）、截屏识图与对话识图 3/3 全部跑通（10.8s，且自动清理临时会话与图片，未写测试账）。

## 2026-12-29 · iOS 1.11.0（30）轻量化提速与文档同步

- 原因：进一步压缩客户端识图上传体积并增强 JSON 金额解码兼容性；同步清理客户端与文档中的旧本地 OCR 说明。
- 改动：
  - iOS（`1.11.0 (30)`，仅升构建号 `29 → 30`）：`Integration.swift` 与 `ChatView.swift` 将识图上传压缩收敛至 `1024px / 450 KB`；`ChatDraft` 兼容 JSON 数字/负号/货币符号金额与空字段；`API.swift` 与 `ServiceURL` 细化超时、离线与断连报错并正确透传取消。
  - 官方服务端模型调度与权限调整详情记于私有运维仓库日志。
  - 同步更新 `README.md`、`docs/account.md`、`docs/connect.md`、`android-native/README.md`、`ios-native/README.md`，移除已下线的本地 OCR 与 Google ML Kit 统计说明，补齐纯视觉 AI、多模型回退、iPhone 3 步快捷指令与 Android 磁贴/浮标文档。
- 结果：后端回归、Ruff 与 Swift 金额解码回归通过；iOS `1.11.0 (30)` 已上传 TestFlight 并挂载内部与公开测试组。
