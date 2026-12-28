# 记元 iOS

SwiftUI 客户端，iOS 26 及以上。使用支持该 SDK 的 Xcode 打开 `Money.xcodeproj`，选择 Money 和模拟器。工程文件已提交；调整工程结构请修改 `project.yml` 后运行 `xcodegen generate`。

```sh
xcodebuild -project Money.xcodeproj -scheme Money -configuration Debug -destination 'generic/platform=iOS Simulator' build
```

Debug 默认使用本机演示账本 `http://127.0.0.1:4297/api`。在[服务端](https://github.com/miloquinn/origo-money)运行 `.venv/bin/python preview.py`，仅用合成数据。Release 默认使用官方站，自行签名需设置自己的团队和 Bundle ID。已签名的官方付款模板不入库，缺少模板时按应用内配置步骤创建快捷指令。

## 自建

先保存草稿并退出登录，点登录页底部「更换 → 自建」，输入 HTTPS 根地址，用该实例的本地账号登录。数据不自动迁移。请勿将元知密码或官方快捷指令专用码填到自建站。

「对话」顶部可选手机识图或自定义模型。前者向当前账本发送识别文字，后者使用本人 Key 直连兼容的 HTTPS 模型 API，包含近期对话和所选图片。仅官方元知账号可用元知 AI。

`Sources/API.swift` 负责会话请求及安装标识，`Store.swift` 负责状态切换，`Integration.swift` 负责模型配置、识图和发送。图标与分类资源已包含在项目内。
