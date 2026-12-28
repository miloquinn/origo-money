# 本机开发与测试

[首页](../README.md) · [工程导航](../Project.md) · [账本接口](../contract.md) · [账号接口](../account-contract.md)

使用 Python 3.12 和 uv。以下命令都在服务端仓库根目录执行。网页随 FastAPI 一起启动，无需另装前端工具。只想部署长期使用的实例，请看 [Docker 自建指南](../SelfHost.md)。

## 用演示账本看效果

```sh
uv sync --frozen --python 3.12
.venv/bin/python preview.py
```

浏览器打开 <http://127.0.0.1:4297/>，点「使用旧访问码」。演示码取自 [preview.py](../preview.py) 写入临时 `owner.key` 的字符串。演示数据为合成流水，退出进程后消失。不要导入真实账单或把演示端口开放到公网。

同一台开发机上的 [iOS 模拟器](https://github.com/miloquinn/origo-money-ios) 和 [Android 模拟器](https://github.com/miloquinn/origo-money-android) 默认连接这个演示服务。分别选择「使用原访问码」和「原访问码」。也可以先在网页打开「设置 → 开始设置」建立临时账号，再用该账号登录手机。完成设置后原码失效。

## 保留本机测试数据

```sh
uv sync --frozen --python 3.12
MONEY_DIR="$HOME/.money-dev" .venv/bin/uvicorn server:create_app --factory --host 127.0.0.1 --port 4296 --no-access-log
```

打开 <http://127.0.0.1:4296/>，首次读取本机 `$HOME/.money-dev/owner.key`，按[开通说明](../SelfHost.md)创建账号。按 Ctrl+C 停止，再用相同目录启动即可继续。请给测试环境单独的数据目录。

macOS 也可双击根目录里的 `启动账本.command`。这个脚本固定读写仓库下的 `data/`，首次运行前应检查该目录是否已有数据。

## 核对改动

| 要验证的内容 | 在仓库根目录运行 | 前提 |
| --- | --- | --- |
| API、账本和权限 | `.venv/bin/python -m pytest -q` | 开发依赖 |
| 网页记账、筛选和导入 | `.venv/bin/python check_ui.py` | 本机 Chrome |
| 登录和账号管理 | `.venv/bin/python check_account_ui.py` | 本机 Chrome |
| 两实例隔离及重建 | `.venv/bin/python check_docker.py` | Docker 和 Compose v2 |

测试使用临时数据。调整依赖时同时更新 uv 锁文件和 Docker 安装清单，保留哈希。

```sh
uv lock
uv export --frozen --no-dev --no-emit-project --no-header --no-annotate -o requirements.txt
```
