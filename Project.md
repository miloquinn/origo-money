# 记元工程导航

服务端、网页和两个手机客户端在同一个仓库里维护，各自独立构建和发布。

| 目录 | 用途 | 说明 |
| --- | --- | --- |
| 根目录、web/ | Python API、网页、Docker、跨端协议 | [自建指南](SelfHost.md) |
| ios-native/ | SwiftUI、识图、钥匙串与快捷指令 | [iPhone 版](ios-native/README.md) · [维护记录](ios-native/Log.md) |
| android-native/ | Compose、识图与系统密钥库 | [Android 版](android-native/README.md) · [维护记录](android-native/Log.md) |
| design/ | 分类、渠道和应用图标的生成脚本 | 见下文「跨端资源」 |

## 服务端

- [README](README.md) 是产品入口，[自建指南](SelfHost.md) 介绍 Compose、域名、升级与恢复。[维护记录](Log.md) 列出验证边界。
- `docs/` 包含[记账与导入](docs/guide.md)、[手机与模型](docs/connect.md)、[账号与自动化](docs/account.md)和[本机开发](docs/development.md)。`docs/images/` 存放合成账本的界面截图与首页组合图。
- `server.py` 创建站点、执行访问检查，`accounts.py` 管理本地账号、设备、邀请和会话。见 [账号接口](account-contract.md)。
- `ledger.py` 与 `books.py` 处理金额、对账、分类、分账与汇总。见 [账本接口](contract.md)。
- `assistant.py` 与 `dialogue.py` 处理规则识别和草稿。`agent_api.py` 与 `money_mcp.py` 提供[按账本和月份授权的 MCP](AgentAPI.md)。
- `web/` 由 API 同源提供。`Dockerfile` 与 `.dockerignore` 控制镜像内容，`compose.yaml` 负责启动与持久化。
- `test_*.py`、`check_docker.py` 和 `check*_ui.py` 使用临时数据。`preview.py` 仅供回环演示。
- `quick_capture.py` 负责个人快记配对、请求防重和限时确认，`quick_ai.py` 负责按授权调用模型及核对支付状态，`quick_takeaway.py` 兼容旧版外卖预览，`payment_push.py` 处理提交后的灵动岛通知。iPhone 入口见 `ios-native/quick_template.py`、`ios-native/Shared/` 和 `ios-native/Island/`。

## 跨端资源

`design/` 下的脚本一次生成三端资源。仓库已包含生成产物，正常构建无需重新生成。分类图标键存入数据库，发布后需保持兼容。`categories.py` 生成分类样式与关键词，`channels.py` 生成渠道标识，`icons.py` 生成应用图标。修改资源后检查三端的差异。
