# 记元

**手机记账，电脑对账。账本放在哪，你决定。**

一个可以自己部署的中文记账应用。iPhone、Android 和浏览器都能直接连接你的服务器。服务端、网页和两个手机客户端的源码都在这个仓库里，数据保存在 SQLite 里。

[官网](https://money.origo.xin/) · [开始自建](SelfHost.md) · [第一次记账](docs/guide.md) · [换服务器和模型](docs/connect.md) · [iPhone 版](ios-native/README.md) · [Android 版](android-native/README.md)

![记元三端实拍，网页查看月度账单，iPhone 核对两笔草稿，Android 浏览深色明细。均为演示数据。](docs/images/cover.png)

## 一句话，分清两笔账

> 买相机花了 3800，旧机卖了 1500 还没到账。

记元把这句话拆成两笔草稿。核对后，买相机的 3,800 元记支出，旧机的 1,500 元留在「待收款」，暂时不算收入。收到钱那天，点开原来那笔，按实际金额和日期确认到账。

平时用「＋」随手记，月末再把微信支付、支付宝的对账文件导进来。遇到金额相同、时间相近的手记，记元会把两笔放在一起让你核对，默认跳过相似项。[用一张电影票试试查重 →](docs/guide.md)

## 在自己的服务器上运行

准备好 Git、Docker 和 Compose v2，在终端执行以下命令。

```sh
git clone https://github.com/miloquinn/origo-money.git
cd origo-money
docker compose up -d --build --wait
```

1. 同机打开 <http://127.0.0.1:4296/>。默认只监听宿主机回环地址，远程部署可用[自建指南](SelfHost.md)里的 SSH 隧道。
2. 在服务器的私密终端运行 `docker compose exec money cat /data/owner.key`。首次在网页点「使用旧访问码」，进入「设置 → 开始设置」，创建本地账号并离线保存恢复码。不要公开访问码。
3. 为站点配置独立域名和 HTTPS。手机先保存草稿并退出登录，再点「更换 → 自建」，填写站点根地址，如 `https://money.example.org`，使用该站的账号登录。

**请保留数据卷。** 重建容器可以沿用原账本，`docker compose down -v` 会删除卷。升级前先[备份并演练恢复](SelfHost.md)。只想看看效果，可以[启动临时演示账本](docs/development.md)。

## 装到手机上

| | 安装 | 源码 |
| --- | --- | --- |
| iPhone，iOS 26 及以上 | [通过 TestFlight 参与测试](https://testflight.apple.com/join/MpqARqSV) | [ios-native](ios-native/README.md) |
| Android 8 及以上 | [下载 1.11.0 安装包 (APK)](https://github.com/miloquinn/origo-money/releases/download/v1.11.0/origo-money-android-1.11.0.apk) · [Release 说明与校验](https://github.com/miloquinn/origo-money/releases/tag/v1.11.0) | [android-native](android-native/README.md) |

## 选服务器，也选谁来处理对话

| | 自建服务 | 官方服务 |
| --- | --- | --- |
| 登录 | 本地账号，管理员邀请成员 | 元知账号 |
| 账本 | 你管理的服务器和备份 | 官方服务 |
| 不接模型时 | 手动记账、账单导入对账 | 同样可用 |
| 使用 AI | 自定义多 OpenAI 兼容 API、自由排序与自动回退 | 元知 AI（实时额度与选模），也可添加自定义备用 API |

识图模型与对话模型支持合并或分开设置，首位额度不足（402）、限流或失败时自动回退到下方备用模型。官方站的元知账号首次使用默认优先元知 AI；自建站不提供元知 AI，可配置自己的视觉/对话模型。

换站不会自动迁移账号、流水或授权。自建无需元知账号。拥有服务器或备份访问权的人可以读取账目，请选择可信主机。

iPhone 与 Android 均已移除本地文字提取与 Google ML Kit 组件，全链路直走多模态视觉 AI 识图。自定义 API Key 经系统钥匙串/密钥库加密保存在手机本机，手机直连指定模型，不交给记元服务器。[查看配置和数据去向 →](docs/connect.md)

## 从这里继续

| 想做什么 | 看哪里 |
| --- | --- |
| 分开记个人与公司账，查退款、分类和年度趋势 | [使用教程与示例 CSV](docs/guide.md) |
| 邀请家人、管理设备、设置 iPhone 付款快捷指令 | [账号和自动化](docs/account.md) |
| 只让智能体查看指定账本的某个月 | [MCP 接入和权限](AgentAPI.md) |
| 配置域名、迁移备份、升级并回滚 | [自建指南](SelfHost.md) |
| 开发客户端或扩展服务 | [工程导航](Project.md) · [开发与测试](docs/development.md) · [账本接口](contract.md) · [账号接口](account-contract.md) |

记元按北京时间统计人民币账目。截图来自演示环境，未使用真实账单。

## 许可证

记元以 [AGPL-3.0](LICENSE) 开源。你可以免费使用、自建和修改，也可以商用。分发修改版，或用修改版通过网络向他人提供服务时，要按同一许可证向对方提供完整源码。

- 历史版本曾引入 Google ML Kit，现已全面移除；[附加许可](LICENSE-EXCEPTION.md) 仅作历史版本参考。
- 「记元」的名称和图标不在授权范围内，见[品牌使用说明](TRADEMARKS.md)。
- 微信支付和支付宝的渠道图形来自 Simple Icons v14，仅用于标识支付渠道，商标归各自权利人。
- 想参与开发，先看[贡献说明](CONTRIBUTING.md)。
