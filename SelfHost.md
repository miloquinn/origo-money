# 自建记元服务

自建实例使用本地账号和独立的 SQLite 数据库。网页由同一服务提供，手机直接连接你的 HTTPS 域名。自建不需要元知账号、官方 API 密钥或外部数据库。换服务器不会迁移流水、邀请、快捷指令或 MCP 授权。账本存储在服务器上，服务器管理员能够读取数据库和备份，请选择信任的主机。

[回到首页](README.md) · [手机接入图解](docs/connect.md) · [邀请成员与恢复账号](docs/account.md)

## Docker 快速启动

准备带 Compose v2 的 Docker。尚未获取源码时先运行 `git clone https://github.com/miloquinn/origo-money.git`，再进入 `origo-money` 目录。在服务端仓库根目录执行以下命令。首次需要联网下载基础镜像及锁定的 Python 依赖。

```sh
docker compose up -d --build --wait
docker compose ps
```

默认只发布到宿主机的 `127.0.0.1:4296`。端口冲突时在本地 `.env` 写入 `MONEY_PORT=4396`，同步修改代理目标。单实例、单进程运行，持久卷为 `ledger`，容器内路径为 `/data`。不要随意更改 Compose 项目名或所在目录名，否则可能挂载新卷。

1. 同机打开 http://127.0.0.1:4296/ 。远程服务器可先在本地运行 `ssh -N -L 4296:127.0.0.1:4296 user@your-server` 建立隧道。
2. 在服务器的私密终端运行 `docker compose exec money cat /data/owner.key`。仅首次使用，切勿把结果发给别人、填到其他站点或写入配置。
3. 点击「使用旧访问码」，粘贴后进入「设置 → 开始设置」，创建本地管理员并离线保存恢复码。开通后旧码失效，替换文件无法重置密码。其他人使用「管理成员」生成的一次性邀请码注册。
4. 用独立域名和 HTTPS 反向代理。以下 Caddy 示例适用于代理运行在宿主机的情况。保留原 Host，禁止记录认证头、请求正文和访问码。不要把数据卷映射到静态文件目录。

```caddy
money.example.org {
    request_body {
        max_size 6MB
    }
    reverse_proxy 127.0.0.1:4296
}
```

检查 `/api/auth/mode` 返回的两个字段均为 false，匿名访问 `/api/entries` 返回 401。默认容器忽略转发头，同一代理后的访问可能共享登录限流，连续失败出现 429 时请稍后再试。只在受控网络提供注册和管理入口。

## 手机与模型

手机先保存草稿，进入「设置 → 退出登录」，在登录页底部点「更换 → 自建」。填站点根地址，例如 `https://money.example.org`，不带 `/api`。核对域名后使用本地账号登录。切回官方站也要重新登录。网页直接打开目标站点。不同实例请用不同域名，不要只用端口区分浏览器 Cookie。

- 「手机识图」在本机识别图片，文字和近期对话发给当前账本服务，使用规则解析，不需模型 Key。
- 「对话」顶部点模型名，选「自定义」，填 HTTPS API 根地址、模型名和自己的 Key。客户端自动追加 `/chat/completions`。可用支持此接口的字节火山方舟等服务，根地址按供应商配置，可包含版本路径。图片需要模型支持。Key 按服务器和账号存于手机，直连所选模型。主动发送会提交文字、近期对话和所选图片，费用及留存取决于该服务。切换模型前请清空对话并移除待发图片。
- 元知 AI 仅用于官方站的元知账号。自建端不提供元知登录、转发或计费接口。快捷指令和 MCP 需用本实例地址、重新签发的专用码或授权。不要把本地码填入指向官方站的模板。

默认 Docker 配置也不启用快捷指令云分类。若运维方主动配置服务器端分类，须向使用者说明商户名称会发送给谁。仅当进程同时收到 `MONEY_AI_URL`（完整 HTTPS 请求地址）、`MONEY_AI_MODEL` 和 `MONEY_AI_KEY` 才发送处理过的商户名。手机自定义模型无需设置这三项。

## 备份、升级与恢复

备份包含明文账目和访问凭据。加密后在受限位置保存，勿提交 Git。使用同一项目名操作，先停止写入并完整备份卷。以下命令在宿主机执行，备份写到仓库外。

```sh
set -eu
umask 077
backup="$HOME/money-$(date +%Y%m%d-%H%M%S).tar.gz"
docker compose stop money
docker compose run --rm --no-deps -T money tar -C /data -czf - . > "$backup"
tar -tzf "$backup" >/dev/null
docker compose up -d --wait
```

记录对应提交号。升级时检出目标版本，重新执行启动命令。保留旧卷和代码。需要恢复时用兼容版本和**全新项目名**，仅向空卷解包。将下例中的项目名改成未使用的值。

```sh
export COMPOSE_PROJECT_NAME=money-recovery MONEY_PORT=4397
docker compose build money
docker compose run --rm --no-deps -T money sh -ec 'test -z "$(ls -A /data)" && tar -C /data -xzf -' < "$backup"
docker compose run --rm --no-deps -T money python -c 'import sqlite3; db=sqlite3.connect("file:/data/money.sqlite?mode=ro",uri=True); assert db.execute("PRAGMA quick_check").fetchone()==("ok",) and not db.execute("PRAGMA foreign_key_check").fetchone()'
docker compose up -d --wait
```

登录恢复实例，核对账本、流水数量及月度汇总，确认备份后新增数据的处理方案再切换。勿将旧快照直接覆盖现库。普通停止可用 `docker compose down`，带 `-v` 会删除数据卷。
