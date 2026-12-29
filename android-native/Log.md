# 维护记录

## 2026-12-28 · 整理 Android 工程

- 原生项目独立建仓。保留已有顶栏与 MCP 工作，未在拆分过程中修改版本号或安装正式包。
- 登录失败页可退出并换站，退出请求固定发送到原站。只有官方元知账号可选择元知 AI，旧独立连接不再恢复。
- 自定义 HTTPS 模型根地址不再限定 /v1。无法读取配置时阻止发送，更换模型时要求先清空对话、移除待发图片，避免旧图被重试到其他服务。
- Debug 增量构建和 12 项单测通过。仅验证本地演示服务，未使用真实模型或用户账目。

## 2026-12-28 · Android 使用图解

- README 加入合成数据的月度总览、深色明细、对话草稿和年账单，补充换站、按账本授权、识图和自备模型的步骤。
- 使用现有 Debug 包和独立模拟器查看各页面，核对网页与 Android 金额。文档和图片已检查桌面与手机宽度。本次仅维护图文，不改版本、应用代码或正式安装包。

## 2026-12-28 · 1.9.2（17）MCP 接入与浮动顶栏

- 接入说明在列表卡片内展开时，与服务地址及入口叠印，卡片下方空白过大，授权按钮落在导航后。将指南移到独立的 MochiSheet，标题和完成按钮固定，步骤可滚动。二级设置页的底部安全距离放在滚动区外，主页保留悬浮导航。
- 总览和明细共用 MonthViewport，按标题和搜索区实际高度预留首项与刷新位置。Android 12 起列表背后使用 Mochi 渐进模糊，旧系统使用渐变遮罩。标题按钮不参与模糊。
- 使用临时本地账户，按 PKT110 约 347 dp 宽度核对总览滚动、服务地址换行、独立新建授权入口、指南半屏及上拉展开。未生成授权或改动正式账目。Mac 多构建并行时模拟器曾发生输入超时，桌面和蓝牙也超时，之后降低渲染分辨率保持布局宽度重测。
- Debug 构建、12 项单测、正式包签名、正式地址与凭据检查通过。需要恢复旧布局时，以 1.9.1 源码和更高版本号重新签名覆盖安装，避免卸载。
- 追加验证：深色 130% 字号下展开、上拉和关闭指南，检查明细滚动、搜索、筛选。PKT110 保数据覆盖安装，回读 1.9.2（17）及启动进程。未在真机读取个人账目，未验证 Android 11 及以下遮罩。

## 2026-12-28 · 1.9.3（18）顶栏与系统状态栏

- 1.9.2 把状态栏避让放在整个 MonthViewport 上，列表与磨砂从状态栏底部才开始。改为从窗口顶端连续绘制，标题按系统安全区避让开孔。首项与刷新指示器共用安全区和实测标题高度，搜索和筛选展开时同步调整。系统图标跟随应用主题。
- PKT110 回读状态栏 135 px，仅用于复核，未写死。带开孔的 Pixel 模拟器使用临时演示账本检查总览首屏、深浅色滚动、主题切换、明细和刷新指示器。未在真机查看私人账目，未实测 Android 11 及以下。
- 最终 Debug、12 项单测、Release 签名和正式地址与凭据检查通过。PKT110 从 1.9.2（17）保数据覆盖，启动并回读为 1.9.3（18）。若要恢复此前布局，将本次 MonthViewport 与系统栏修改回退后递增版本号重新签名覆盖，不卸载。

## 2026-12-28 · 1.9.5（20）安卓无障碍自动记账

- 原因：安卓此前仅支持手动或分享截图记账，付款后仍需多步操作。
- 改动：新增可选无障碍服务 `AutoBookkeepingService`（仅白名单 9 个支付包名，`isAccessibilityTool=false`、`flagDefault`）、纯 Kotlin 解析器 `PaymentParser`（支持拆分符号/小数/千分位金额、退款详情核对、渠道与分类预测、防聊天/订单列表误触）、`TYPE_ACCESSIBILITY_OVERLAY` 底部确认悬浮卡片 `AutoBookkeepingOverlay` 及「设置 → 自动记账」页（总开关、按应用过滤、权限与「受限制的设置」引导、示例预览卡片）。复用现有 `/api/entries` 的 `request_id` 幂等与 `confirmed_duplicate` 防重确认，默认写入个人账本，无需改动服务端。
- 复审修复：补强 `mergeNodes()` 连续金额折叠与 `-¥` 合并；显式 `实付` 为 0 或冲突时直接放弃不回落代金券/订单额；新增 `sessionEpoch` 同步作废与 `hasSessionHint` 轻量会话判断（避免事件流触发 KeyStore 解密）；锁屏与熄屏立即撤下悬浮窗；跟踪 `savedDismissTask` 与 `dismissing` 防止误触和误关新卡；原付款入账后即时刷新账本并在 401/重复提示中保留已记状态；芯片热区 48dp 并接入 `selectableGroup` / `liveRegion`；修复悬浮窗阴影裁切与预览卡片点击穿透；非个人账本点「编辑」时提示核对账本。
- 验证：25 项 JVM 单测通过（含新增 13 项 `PaymentParserTest`）。模拟器连本地临时演示服务 `preview.py`，实测深/浅色设置页、服务绑定状态、真实 `TYPE_ACCESSIBILITY_OVERLAY` 弹出、芯片滚动与预览、支出保存（`瑞幸咖啡 ¥18.50`）、退款详情双笔保存（`某充电桩 −¥2.00 / +¥0.57`）及「编辑」回填跳转。Release 包 R8 压缩、v2/v3 签名、生产地址、无凭据/调试残留与无障碍 XML 白名单校验通过。Android 测试机从 1.9.4（19）原地覆盖安装并回读 1.9.5（20），`firstInstallTime` 未变，冷启动 223ms 无崩溃。未在真机开启无障碍并实测真实微信/支付宝等支付页面，也未测 Android 8–12 实机。
- 回滚：`out/capture/android-before.apk` 保留上一版安装包；若需回退，在回退源码后递增版本号重新签名覆盖安装，避免卸载。

## 2026-12-28 · 1.9.6（21）双通道自动记账优化与安全加固

- 原因：真机实测发现微信发红包流程（`LuckyMoneyNewPrepareUI → UIPageFragmentActivity → LauncherUI`）不会停留「支付成功」页；同时排查出旧版防抖饿死、容器 `contentDescription` 漏采及 `转账`/`指纹支付`/`红包` 误杀问题。
- 改动：无障碍服务升级为 260ms 节流 + 280ms 尾扫（避免动效/倒计时饿死）、放开小容器 `contentDescription` 采集、支持转账与微信发红包确认过渡态（需返回聊天页且红包气泡增加，取消停留在准备页 600ms 即作废）、白名单新增淘宝（共 10 个包名）并展示非敏感本机诊断状态。新增可选通知监听 `AutoBookkeepingNotificationService` + `NotificationParser` 覆盖微信支付凭证、支付宝交易提醒、免密扣款及可选银行动账短信；悬浮卡片支持支出/转账/退款/退款详情，跨通道按来源去重。
- 复审加固：修复银行短信 `校验码` 误抓风险并改为默认关闭（强制人民币前缀或 `元` 后缀）；微信通知改为精确标题白名单且前置拦截（绝不读取私聊/群聊正文）；锁屏回退通知改为 `VISIBILITY_PRIVATE` + 脱敏 `publicVersion` + `localOnly` + 15 分钟超时，并在设置页接入 Android 13+ `POST_NOTIFICATIONS` 运行时申请；修复金额正则中文逗号 `，` 经 NFKC 转换后误拒、`满25元` 截尾及相邻数字节点拼接错误；`sessionApi` 移入 `Dispatchers.IO`，外部通知不打断在途保存/重复核对，`consumeAutoDraft` 仅在显式 Intent 触发且界面空闲时消费。
- 验证：30 项 JVM 单测通过（`LedgerTest` 10、`PaymentParserTest` 14、`NotificationParserTest` 4、`ServerPolicyTest` 2）。Release R8 压缩、v2/v3 签名、生产地址、无凭据/调试残留与 Manifest/XML 校验通过。Android 测试机从 1.9.5（20）原地覆盖安装并回读 1.9.6（21），`firstInstallTime` 未变，冷启动 253ms 无崩溃。真实支付 App 通知与新无障碍流程待真机开启「通知读取」后实测。

## 2026-12-29 · 1.11.0（22）纯视觉 AI 识图、高自由度模型设置与零 OCR 无障碍

- 原因：旧版 ML Kit 本地文字提取与正则解析对复杂订单、外卖、退款截图泛化不足，且模型设置不支持多接口自由排序、识图/对话分离及无额度自动回退。
- 改动：
  - 彻底移除 `com.google.mlkit:text-recognition-chinese`、`PaymentParser.kt`、`NotificationParser.kt` 及旧单测，全链路统一为多模态视觉 AI 识图（`VisionImageCoder` 1024px / 450 KB 白底 JPEG）。
  - 新增 `AIModelSettings` / `AIProvider` / `AIEngine` / `AISettingsScreen`：支持合并或分开设置「识图模型 / 对话模型」、官方元知 AI 实时额度查询与模型选择（严格限定官方服务器 + 元知账号）、无限自定义 OpenAI 兼容接口（AndroidKeyStore 加密、`GET /models` 拉取、逐条连通测试）、上下移动排序、自动回退（402/429/401/403/5xx/超时），平滑迁移 v1 配置。
  - 改造全入口：对话传图直传视觉 AI 并显示命中模型与回退提示；系统「分享截图 → 记元」接入 `QuickCaptureSession` / `QuickCaptureDialog`（支持已付单笔自动入账 + 修改、409 防重确认与转对话继续问）；无障碍服务 `AutoBookkeepingService` 切换为 `canTakeScreenshot="true"` 零文字抓取纯视觉截屏（新增下拉控制中心「记元识图」磁贴 `QuickCaptureTileService`、支付应用侧边可拖动轻浮标与支付结果页类名白名单自动截屏，锁屏/密码框/聚焦输入框绝不截屏）；可选通知监听 `AutoBookkeepingNotificationService` 改为 `NotificationGate` 前置隐私拦截后交 AI 提取。
- 独立复审加固（13 项全修）：`AISettingsStore` 活跃账号作用域绑定 `serverAddress` 并为 `backgroundAiContext` 补 `sessionEpoch` 竞态校验；通知服务丢弃 `FLAG_GROUP_SUMMARY` / `CATEGORY_MESSAGE` / 消息样式通知并去重，`NotificationGate` 补全微信多行摘要及支付宝/抖音/淘宝/拼多多/京东/美团官方标题门禁与英文 OTP/待付款拦截；元知通知解析限长 3900 字符且无显式 `status` 时保守降级 `REVIEW` 不自动入账；自建站隐藏所有元知示例文案与域名提示；无障碍取消与延时任务补 `captureSeq` 与可取消 `Runnable`、`hasSensitiveFieldOnScreen` 优先 O(1) `findFocus(FOCUS_INPUT)` 并在截屏前复检、API 30 下拉磁贴补 `GLOBAL_ACTION_BACK`、`presentExternalVision` 移至主线程判定防止漏发回退通知；`QuickCaptureSession` 上提至 `MoneyModel` 防转屏重复识图/入账，补齐个人账本按精确 `time` 回查、多草稿 409 恢复、401 `expired(e)` 与 `openScreenshot` 并发锁；`AutoBookkeepingOverlay` 修复窗口复用取消旧 `saveJob`、多草稿自选分类生效、`consumeAutoDraft` 刷新后打开已记条目而不误回落新建；封装 `JSONObject.optNonNullString` 防 JSON `null` 变字面量 `"null"`；`SettingsHome` 移至 `Dispatchers.IO` 避免重组主线程解密 KeyStore；编辑器 URL/模型 ID 改用 `PlainInput`、`testingIds` 支持并发测试。
- 验证：19 项 JVM 单测通过（`LedgerTest` 10、`AISettingsAndVisionTest` 7、`ServerPolicyTest` 2）；Release R8 压缩与 `lintVitalRelease` 通过，APK 缩至 2.2 MB（v2/v3 签名校验通过，确认无 ML Kit/OCR 残留、无调试地址/个人凭据、`canTakeScreenshot=true` 与全部服务声明完整）。Android 测试机原地保数据覆盖安装并回读 `1.11.0 (22)`，冷启动无崩溃。真实支付页面的无障碍截屏、磁贴与通知流程待真机开启权限后实测。

## 2026-12-29 · 1.11.0（23）统一全页面悬浮渐进模糊顶栏与边到边滚动

- 原因：设置二级页（如「自动记账」「AI 模型」）将底栏留白放在 `verticalScroll` 外部导致底部被硬裁切，且设置、导入、年账单、统计与对话页未共用总览/明细的悬浮渐进模糊顶栏。
- 改动：在 `Theme.kt` 提炼共享视口组件 `FloatingBarViewport` 与二级顶栏 `SubPageBar`，统一接入 `OverviewScreen`、`LedgerScreen`、`ImportSettings`（设置首页/全二级页/导入）、`YearScreen`、`StatsScreen`（含明细）及 `ChatScreen`；底部留白全部移入滚动容器内部，全应用实现顶部渐进模糊悬浮顶栏与底部 edge-to-edge 穿玻璃底栏滚动。
- 验证：19 项 JVM 单测、Release R8/v2/v3 签名通过；Android 测试机原地覆盖至 `1.11.0 (23)`，实拍验收设置、自动记账（顶与滚动后）及 AI 模型页顶部渐进模糊羽化、底部穿玻璃底栏与元知 AI 实时额度显示均正常。
- 回滚：如需回退，切回上一版本源码并递增 `versionCode` 重新签名覆盖安装，切勿卸载。
