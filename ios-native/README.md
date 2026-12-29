# 记元 · iOS

用 iPhone 记一笔，回到电脑上对账。SwiftUI 原生客户端，支持 iOS 26 及以上，可连接官方服务或自己部署的记元服务器。

[部署服务端和网页](../SelfHost.md) · [使用教程](../docs/guide.md) · [Android 版](../android-native/README.md)

| 看本月结余 | 对话拆分草稿 | 待收款 |
| --- | --- | --- |
| ![iPhone 月度总览](docs/images/overview.png) | ![买新相机和卖旧机拆成两笔草稿](docs/images/chat.png) | ![保存后总览出现旧机待收款，收入保持不变](docs/images/due.png) |

以上是模拟器中的演示账本。买新相机后，支出增加 3,800 元。卖旧机的 1,500 元还没收到，先留在「待收款」，到账那天点开原笔确认。

## 第一次使用

1. **选择站点。** 官方服务用元知账号登录。已有自建站的话，登录页底部点「更换 → 自建」，填 HTTPS 根地址，例如 `https://money.example.org`，点「使用这个服务器」，用本地账号登录。
2. **记账。** 点「＋」手动填写，或去「对话」说一句「昨天午饭 28 元」。检查分类、金额和日期，再保存。个人和公司账本可以在总览切换。
3. **用快捷指令。** 在「设置 → 快捷指令」将「记元快记」存入「文件」后轻点添加，并绑定 iPhone「轻点背面两下」。指令仅包含 2 个动作（截屏 → 后台 AI 识图记账），官方站与自建站通用，无需配置码。触发后**无需跳出微信或支付宝**，后台调用你排好的「识图模型」并在**灵动岛**弹出结果，点击灵动岛即可修改，也可在岛内一键撤回或确认；截屏不存系统相册，本机最多保留 10 条临时小图并自动清理。[设置与数据去向](../docs/account.md)
4. **对账。** 从「设置 → 导入账单」选择 CSV 或单工作表 XLSX，先看预览。回到[明细](docs/images/ledger.png)搜索某笔流水，在[年账单](docs/images/year.png)看逐月趋势。

切换站点前保存草稿，到「设置」退出登录。账号、设备标识和模型配置按站点隔离，换站不会搬走流水。请勿将元知密码填入自建站。

## AI 模型与 MCP

进入「设置 → AI 模型」或「对话」顶部模型名，可自由配置多模态视觉与对话模型：

- 支持 **合并设置 / 识图与对话分开设置**，自由调整优先级顺序，首位无额度（402）、限流或失败时自动回退到下一个备用模型。
- 官方服务器登录元知账号默认优先使用 **元知 AI**，可查看实时剩余积分与可用模型列表；自建服务器不展示元知 AI。
- 可添加任意多个兼容 OpenAI Chat Completions 的自定义 API，一键拉取 `/models` 并逐条测试连通；凭据保存在系统钥匙串，手机直连目标模型，不经过记元服务器。

[查看模型设置与数据去向](../docs/connect.md)。要让智能体查询或记账，在「设置 → MCP 接入」按账本、时间范围与细粒度权限创建[智能体授权](../AgentAPI.md)。

## 从源码运行

使用支持 iOS 26 SDK 的 Xcode。先按[本机开发指南](../docs/development.md)启动临时演示服务，在网页建立测试账号。打开 `Money.xcodeproj`，选择 Money 和 iPhone 模拟器，运行 Debug。也可以先在 `ios-native/` 目录检查编译。

```sh
xcodebuild -project Money.xcodeproj -scheme Money -configuration Debug -destination 'generic/platform=iOS Simulator' build
```

Debug 默认连接 `http://127.0.0.1:4297/api`。如需接开发机上的隔离 Docker 实例，可在 Scheme 的 Run 启动参数中指定 `-moneyAPI http://127.0.0.1:4296/api`。仅使用测试账号和合成数据。

Release 默认连接官方站。自行签名需要为 App 和扩展设置团队与 Bundle ID。仓库只提供生成器，不包含签名模板。官方模板指向官方域名，禁止用于自建账本。

## 维护入口

`quick_template.py` 生成仅含 2 个动作的后台视觉识图快捷指令模板（截屏 → `QuickCaptureIntent` 后台识图与灵动岛展示），官方与自建通用，零配置码。

[API.swift](Sources/API.swift) 处理会话与安装标识，[Store.swift](Sources/Store.swift) 管理切站状态与零阻塞本地刷新，[Integration.swift](Sources/Integration.swift) 与 [AISettingsView.swift](Sources/AISettingsView.swift) 负责多模型配置、自动回退与纯视觉 AI 识图，[QuickCaptureRunner.swift](Sources/QuickCaptureRunner.swift)、[CaptureCache.swift](Sources/CaptureCache.swift) 与 [PaymentWidget.swift](Island/PaymentWidget.swift) 负责后台 `LiveActivityIntent`、灵动岛结果交互与 ≤10 条受限本地缓存，[QuickCaptureSheet.swift](Sources/QuickCaptureSheet.swift) 处理 App 内液态玻璃识图浮卡，[AutomationView.swift](Sources/AutomationView.swift) 管理快捷指令引导和 MCP。工程文件已入库，调整结构时先改 [project.yml](project.yml)，再运行 `xcodegen generate`。

截图使用合成数据。代码以 [AGPL-3.0](../LICENSE) 授权，名称和图标见[品牌使用说明](../TRADEMARKS.md)。
