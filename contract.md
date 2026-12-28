# 账本接口

正式站点 money.origo.xin。网页从同源 /api 调用，两端原生 Release 固定使用 HTTPS。原生会话与快捷指令分别使用专用 Bearer 凭据，网页使用同源 Cookie 和账号绑定请求头。详见 [账号接口](account-contract.md)。

## 账本与年度

GET /api/books 只返回当前账号的个人账本（0）和公司账本。POST /api/books 提交 name 新建公司。POST /api/books/{id}/rename 提交 name 和 previous（列表里读到的原名），返回更新后的 id、name 和 kind。个人账本固定 id 0，名字可变。本人可改名，1 至 32 字，重名或原名过期返回 409，重复提交同一目标名幂等。流水、导入、年度汇总和助手按 X-Money-Book 选择账本，缺省是个人。GET /api/summary?year=2026 返回 total 和 months，count 含往来，review 统计备注以前缀【待核对】开头的记录。快捷指令只记个人。自动化使用令牌内的账本范围，不能附带其他账本头。

POST /api/assistant 只提交 text 和可选的 ocr 文字，查询汇总或返回草稿。官方账号用 POST /api/assistant/origo，复用当前记元登录状态。官方 AI 接收 text、ocr 及最近 10 条 history，不直接读取流水。自建站只提供规则解析与当前用户的账本查询，不提供元知接口。自定义模型由手机直连用户指定的 HTTPS 服务，使用 OpenAI 兼容的 chat/completions。草稿必须进入编辑器确认，通过原有幂等接口保存。支付标识主要来自备注里的渠道凭据，手动更改备注可能改变标识。

## 待收款

助手草稿 kind=receivable。保存时使用 transfer 与备注前缀【待收款】兼容旧端。新版将它排除在已发生转账、支出和收入之外，在 summary.receivable 中单列，count 含这类记录。手机总览展示所有月份尚未收到的款项。核对后将同一 id 更新为 income，去掉该标记，按实际收款时间归月。服务端版本检查避免重复确认。移动端只在当前账号和账本中判断关联，不相信模型生成的 id。候选只有一笔时才自动带出，核对后保存，改状态前务必确认实际到账。上传截图默认手机 OCR，账本服务接收识别文字和最近对话。

## 流水
GET /api/session 校验当前用户。GET /api/entries 取全部未删除的流水，返回数组。时间按北京时间处理。
```json
{"id":1,"version":1,"time":"2026-12-27T12:30:00","kind":"expense","cents":1850,"merchant":"咖啡馆","category":"餐饮","note":"","source":"manual"}
```
POST /api/entries 传业务字段与同一份草稿固定的 request_id，新建不传 id、version、source。响应丢失后重发同内容会拿到原记录，已处理且内容不同返回 409。PUT /api/entries/{id} 带 version。DELETE /api/entries/{id}?version=… 软删除。版本冲突时先刷新核对，覆盖必须显式选择。401 重新登录。

cents 为正整数分。净支出等于 expense 减 refund。公司销售退款 sales_return 抵减收入，结余等于净收入减净支出。transfer 不计入收支。来源为 manual、xiaobu、reconcile、shortcut 或 agent。xiaobu 沿用历史标识，统一表示文件导入。自动化接口（MCP 与 REST）另见 [AgentAPI.md](AgentAPI.md)。

## 导入
POST /api/import?commit=false 使用 multipart 的 file 预览同一份 CSV 或 XLSX。返回 added、skipped、warnings、rows（最多 10 条）、month（最新新增月份或 null）、revision 及 similar。相似项含 index、item（不含 note）和 previous（time、merchant、source、device）。只比对未删除的手记和快捷指令流水，类型及金额一致，时间相差不超过两分钟。默认跳过。
确认时 commit=true，原文件、预览的 revision 及用户明确选中的每个 include 索引分别作为表单字段。若预览后账本有变化，返回 409，应重新预览并清空旧勾选。成功后刷新流水。
网页 web/api.js 导出 login、logout、load、save(entry, requestId)、remove、importFile(file, commit, revision, include)。

## 快捷指令
POST /api/shortcut 单独使用当前用户的快捷指令访问码，JSON 字段为 text 和 request_id。读取返回的 message 显示通知。专用码无权读取总账。

## 设备与重复提醒

entries.device 是查询时解析的设备名，缺失或空串表示未知。新增、导入使用当前已认证设备，修改不替换来源。改名不改变流水的版本和金额。
POST /api/entries 在同一写事务先匹配 request_id，再核对同用户、账本、类型、金额及前后 60 秒内未删除的流水。409 含 duplicate 和 confirmation 时客户端对照显示，不自动重发。明确保留两笔时原请求附 confirmed_duplicate。变更内容、候选版本或重启服务后需要重新确认。其他 409 仍按原冲突处理。快捷指令保留同商户 90 秒保护，其他商户新增 60 秒保护，不返回已有流水。导入仍按两分钟预览规则。
