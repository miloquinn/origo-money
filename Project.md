# 记元工程导航

服务端和同源网页由一个仓库维护。客户端独立构建和发布。各仓库单独检出，无需递归拉取。

| 仓库 | 开发目录 | 用途 |
| --- | --- | --- |
| [origo-money](https://github.com/miloquinn/origo-money) | 根目录 | Python API、网页、Docker、跨端协议与资源生成 |
| [origo-money-ios](https://github.com/miloquinn/origo-money-ios) | ios-native/ | SwiftUI、识图、钥匙串与快捷指令 |
| [origo-money-android](https://github.com/miloquinn/origo-money-android) | android-native/ | Compose、识图与系统密钥库 |

## 服务端

- [README](README.md) 是产品入口，[自建指南](SelfHost.md) 介绍 Compose、域名、升级与恢复。[维护记录](Log.md) 列出验证边界。
- `docs/` 包含[记账与导入](docs/guide.md)、[手机与模型](docs/connect.md)、[账号与自动化](docs/account.md)和[本机开发](docs/development.md)。`docs/images/` 存放合成账本的界面截图与首页组合图。
- `server.py` 创建站点、执行访问检查，`accounts.py` 管理本地账号、设备、邀请和会话。见 [账号接口](account-contract.md)。
- `ledger.py` 与 `books.py` 处理金额、对账、分类、分账与汇总。见 [账本接口](contract.md)。
- `assistant.py` 与 `dialogue.py` 处理规则识别和草稿。`agent_api.py` 与 `money_mcp.py` 提供[按账本和月份授权的 MCP](AgentAPI.md)。
- `web/` 由 API 同源提供。`Dockerfile` 与 `.dockerignore` 控制镜像内容，`compose.yaml` 负责启动与持久化。
- `test_*.py`、`check_docker.py` 和 `check*_ui.py` 使用临时数据。`preview.py` 仅供回环演示。

## 跨端资源

三仓按表中目录检出后才运行 `design/` 下的生成脚本。各仓已包含生成产物，正常构建无需重新生成。分类图标键存入数据库，发布后需保持兼容。`categories.py` 生成分类样式与关键词，`channels.py` 生成渠道标识，`icons.py` 生成应用图标。修改资源后分别检查三个仓库的差异。
