# 记元账号接口

## 官方站 1.6

GET /api/auth/mode 返回 origo 与 open_signup。官方站启用二者，用户名和恢复码入口关闭。所有元知账号通过原生邮箱与密码验证。登录路径不使用 OAuth、浏览器跳转或手动绑定。POST /api/auth/email 提交 email、password、device。若返回 mfa_required 及 challenge，再向 /api/auth/email/mfa 提交 challenge、code、device。challenge 为内存中的短期一次性随机值，错误后重新登录。支持验证器及元知允许的恢复码，不支持仅通行密钥的验证。已登录用户的 username 是元知邮箱，origo 为 true，display_name 是独立昵称。首次登录按固定 UUID 分配 member，绝不因同名或同邮箱取得已有权限。

浏览器用 HttpOnly Cookie 与 X-Money-Web、X-Money-User，手机使用 Bearer。登录结果对外只发记元会话。元知会话凭据在服务端用每个会话独立生成的密钥加密，数据库不存该密钥或用户口令。按元知有效期续期并检查 UUID，写操作和 /session 检查元知会话，普通读请求最多缓存 45 秒。管理操作先 POST /api/account/reauth 提交 password 和可选的 code，返回的 proof 仅在原会话中有效 60 秒，使用一次后失效。将该 proof 填入后续操作的 password 字段。退出或超时清除未保存内容。

1.6.2 资料卡沿用登录、GET /session、GET /account 和 POST /account/profile 的 user。官方账号的 username 仍为登录邮箱，handle 是可选的元知用户名。display_name 默认采用元知昵称，记元内主动改过的昵称优先。旧数据仅将初始的元知用户和首个管理员原名判为默认。avatar_path 仅接受与已验证身份相同的版本化头像相对路径。移动端只从固定的元知账号域名取图，不附带记元凭据，不跟随跳转。没有头像时使用首字。普通成员和管理员列表均不返回他人的头像和用户名字段 handle。

## 自建实例本地认证

前缀 /api。自建站 GET /api/auth/mode 的 origo 与 open_signup 均为 false。JSON，错误非 2xx {detail:string,message:string}，业务错误 400/403/409/422/429，只有会话失效 401。用户名 username 3–32 个 ASCII 字母数字下划线、点、短横线，以字母数字开头，大小写不敏感。display_name 1–32 字，注册可缺省回退用户名，密码 12–128 字符，去除首尾空白后仍至少 12 字且不得与用户名相同，传输时勿 trim 密码。device 自填网页浏览器/iPhone/安卓手机，最多48字，不传也可以。
- 原生继续 Authorization: Bearer <token>，登录/注册/开通/找回/改密 JSON 返回 {token:string,user:User,recovery_code?:string}，token 存现有安全存储。Web 侧除 GET /session 和四个未登录入口外，所有读写均须传 X-Money-User 为本页绑定的用户 ID（与当前会话不同则 401）。Web 所有 API 带 X-Money-Web: 1 且 credentials same-origin，自动 HttpOnly 会话，以上响应没有 token，不持久化访问码、密码或 sessionStorage。所有敏感响应仅当前弹窗展示，不写日志。旧原生已存 owner.key 可访问账本和 GET /session，直至成功开通，开通后旧访问码永久失效。
- GET /session -> {ok:true,user:User}，User={id:number,username:string,display_name:string,role:"owner"|"member",needs_setup:boolean}。needs_setup 时 username 为空。旧访问码只用于原账本，进入后保留原功能并在设置/入口显著引导「设置登录账号」，不要静默注册。切换用户/过期必须清空旧账单、编辑器、筛选、草稿、导入预览和缓存，防止延迟请求回填；禁止将过期前的旧草稿给新用户。
- POST /auth/login {username,password,device}；POST /auth/legacy {code,device} 旧访问码换临时会话，只在开通前；POST /auth/register {username,password,invite,display_name?,device} 凭一次性邀请码注册独立账本；POST /auth/setup 需已用旧码授权，body {username,password,display_name?,device} 开通原账本管理员；POST /auth/recover {username,recovery_code,password,device} 用一次性恢复码重设密码。注册、开通、找回响应含一次性展示的 recovery_code，提醒离线保管，明确已保存后再关闭。找回撤销所有旧会话和个人快捷指令。普通改密 POST /auth/password {password:当前密码,new_password,device} 发新会话，撤销其他会话。POST /auth/logout {} 服务端退出当前设备，始终清本机状态。
- GET /account -> {user:User,sessions:[{id:number,device:string,created_at:number,expires_at:number,current:boolean}],events:[{action:string,created_at:number,device:string}],shortcut_enabled:boolean}，action 已是中文。POST /account/profile {display_name} -> {user:User}。DELETE /account/sessions/{id} 撤销其他会话，POST /account/revoke-others {} 撤销其他全部。POST /account/recovery {password} -> {recovery_code:string} 重新生成；POST /account/shortcut {password} -> {code:string} 新建/重置快捷指令专用码，POST /account/shortcut/revoke {password} 禁用。POST /account/delete {password,confirm:"注销账号"} 普通用户不可恢复删除，需明确输入，不允许管理员注销。其余成功返回 {ok:true}。导出可用 GET /entries 前端生成 JSON 下载。
- 仅已开通的管理员，网页管理页 GET /admin -> {users:[{id,username,display_name,role,disabled:boolean,created_at:number}],invites:[{id:number,expires_at:number,used:boolean,revoked:boolean}]}。POST /admin/invites {password} -> {invite:string,expires_at:number} 有效期 7 天，仅展示一次；DELETE /admin/invites/{id} 作废；POST /admin/users/{id} {disabled:boolean,password} 启用/停用普通用户，无权看其账目。
- 手机先退出再切换服务器。更换后清空登录表单和未保存的内容，凭据、安装编号和模型配置按服务器隔离。网页管理打开当前站点的 /#settings ，不在 URL 中携带凭证。



## 设备别名

客户端按服务器保存随机的 UUID v4，记元请求使用 X-Money-Install。只用于关联名称，不替代账号鉴权，不转发给模型。服务端按用户隔离安装标识摘要，旧会话先独立分配编号，收到安装号时关联。GET /api/account 的 sessions[].device_id 代表设备，id 仍代表可撤销的会话。POST /api/account/sessions/{id}/rename 接收 device（1–32 字），只允许改本人有效会话所属的设备。旧记录没有编号时不按机型猜测归属。iOS 官方模板中 device_id 为本账号的编号文本，专用码依然必填。
