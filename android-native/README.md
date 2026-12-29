# 记元 · Android

用手机随手记，用浏览器核对同一本账。Jetpack Compose 原生客户端，支持 Android 8 及以上。可以登录官方服务，也能直连自己的服务器。

[下载 1.11.0 安装包 (APK)](https://github.com/miloquinn/origo-money/releases/download/v1.11.0/origo-money-android-1.11.0.apk) · [GitHub Releases](https://github.com/miloquinn/origo-money/releases/tag/v1.11.0) · [部署服务端和网页](../SelfHost.md) · [第一次记账](../docs/guide.md) · [iOS 版](../ios-native/README.md)

| 月度总览 | 深色明细 | 对话记账 |
| --- | --- | --- |
| ![Android 总览显示月度净支出与结余](docs/images/overview.png) | ![Android 深色模式下按日期查看流水](docs/images/ledger.png) | ![一条消息拆出支出和待收款两笔草稿](docs/images/chat.png) |

以上为模拟器里的演示数据。点总览里的账本名，分开记录个人和公司开支。点[年账单](docs/images/year.png)，按月份查看支出、收入和结余。

## 连上自己的服务器

1. 在手机浏览器打开自建站，确认已配置 HTTPS 并开通账号。管理员可在网页邀请成员。
2. 如已登录，先保存草稿，到「设置」退出。登录页底部点「更换 → 自建」，输入 `https://money.example.org` 这样的站点根地址，末尾不要加 `/api`，点「使用」。
3. 检查域名，用本地账号登录或点「邀请码注册」。在网页选择同一账本和月份，刷新即可核对手机保存的流水。

切回「官方」后用元知账号重新登录。切站不自动迁移流水，凭据、安装标识和模型配置按站点隔离。在新站使用智能体时需重新授权。

## 记账和对账

- 点「＋」手动记账。也可以打开「对话」，试试「买相机花了 3800，旧机卖了 1500 还没到账」。核对两笔草稿后分别保存，未到账的部分暂不计入收入。
- 在「设置 → 导入账单」选择解压后的 CSV 或单工作表 XLSX。先预览相似流水和退款再确认，详见[导入示例](../docs/guide.md)。
- 先切换到目标账本，再进入「设置 → MCP 接入」，为每个智能体单独选择授权月份和有效期。只查账时保持只读，详见 [MCP 指南](../AgentAPI.md)。

## 分享截图记账

付款后在系统截图预览里点「分享 → 记元」，弹出纯视觉 AI 识图确认页，按你在「设置 → AI 模型」排好的识图模型优先级直传压缩轻图（1024px / 450 KB JPEG）识别金额、商户、分类与交易状态。单笔已付款可按开关自动记入个人账本并随时点开修改；待支付与退款永不自动入账；也支持一键「转对话继续问」。未登录时请先登录后重新分享。

## 自动记账（纯视觉无障碍与通知 AI）

默认关闭。彻底移除本地文字提取与正则解析，前往「设置 → 自动记账」，打开开关并按提示在系统无障碍中启用「记元自动记账」：

- **下拉控制中心磁贴（推荐）**：编辑系统快捷开关添加「记元识图」，在任意 App 画面下拉轻点即收起控制中心并截屏交视觉 AI 识图。
- **侧边轻浮标与结果页自动截屏**：在勾选的支付应用（微信、支付宝、京东、抖音、云闪付、美团、拼多多、淘宝）内，可点侧边可拖动小浮标随时截屏，或切入支付结果页自动截屏。无障碍绝不抓取屏幕文字，锁屏、密码框与聚焦输入状态自动跳过截屏。
- **可选通知读取**：经严格隐私门禁过滤普通聊天、群组摘要、验证码、广告与待付款后，仅放行官方支付通知（微信、支付宝、抖音、淘宝、拼多多、京东、美团）与默认关闭的银行动账短信，交对话 AI 提取后弹窗或发脱敏提醒。

屏幕底部确认卡片使用 `TYPE_ACCESSIBILITY_OVERLAY`（无需额外申请悬浮窗权限），支持快速切分类、一键记入个人账本或点「编辑」调整；若开启「已付款单笔自动入账」，单笔已付会自动记账并弹出「修改这笔」入口。若系统提示「受限制的设置」，可在页面内点「打开应用信息」，从右上角菜单允许后再开启。

## AI 模型与自动回退

进入「设置 → AI 模型」或「对话」页顶栏即可配置：

- **合并 / 分开设置**：识图模型与对话模型可共用同一套优先级，也可各自独立排序和开关。
- **官方元知 AI**：仅官方服务器的元知账号可见，实时展示剩余积分与可用模型列表（默认排在首位）。
- **自定义多个 API**：支持添加任意多个兼容 OpenAI Chat Completions 的服务，一键拉取 `/models` 并逐条测试连通；Key 由 AndroidKeyStore AES-GCM 加密保存在本机，绝不上传记元服务器。
- **自动回退**：按从上到下的顺序尝试，首位无额度（402）、限流（429）或超时失败时自动切到下一个可用模型。

Android 端已彻底移除 Google ML Kit 组件，不存在第三方识图 SDK 的诊断或使用统计上报。[查看配置示例与排错](../docs/connect.md)。

## 从源码运行

准备 JDK 21 和 Android SDK 36，设置 `ANDROID_HOME` 或在本机 `local.properties` 中指定 `sdk.dir`。在 `android-native/` 目录执行以下命令。

```sh
./gradlew --max-workers=2 :app:testDebugUnitTest :app:assembleDebug
```

先按[本机开发指南](../docs/development.md)启动临时演示服务，在网页创建测试账号。用 Android Studio 打开 `android-native/`，在 Android 模拟器运行 Debug 并登录。默认服务地址为 `http://10.0.2.2:4297/api`，其中 `10.0.2.2` 指向开发机。

要连接开发机上的隔离 Docker 实例，构建时可加 `-PmoneyApi=http://10.0.2.2:4296/api`。仅用合成数据。Release 默认使用官方站，仓库不含签名材料。

## 维护入口

[Api.kt](app/src/main/java/xin/origo/money/Api.kt) 处理网络和凭据，[MoneyModel.kt](app/src/main/java/xin/origo/money/MoneyModel.kt) 管理会话与切站，[Integration.kt](app/src/main/java/xin/origo/money/Integration.kt) 与 [AISettingsScreen.kt](app/src/main/java/xin/origo/money/AISettingsScreen.kt) 管理多模型配置、自动回退与视觉识图，[AutoBookkeepingService.kt](app/src/main/java/xin/origo/money/AutoBookkeepingService.kt) 与 [QuickCaptureTileService.kt](app/src/main/java/xin/origo/money/QuickCaptureTileService.kt) 负责无障碍纯视觉截屏与下拉磁贴。代码以 [AGPL-3.0](../LICENSE) 授权，名称和图标见[品牌使用说明](../TRADEMARKS.md)。第三方许可见 [Mochi Compose](app/src/main/assets/licenses/)。
