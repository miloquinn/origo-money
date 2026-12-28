// 同源接口。会话由 HttpOnly Cookie 保存，页面不持有也不落盘任何凭据。
const DEVICE = '网页浏览器'
const channel = 'BroadcastChannel' in window ? new BroadcastChannel('money.session') : null
try { sessionStorage.removeItem('money.session') } catch { /* 旧版网页留下的访问码 */ }

// 随机安装标识，只用来区分记账设备，不含硬件信息。localStorage 按站点隔离，不同后端各有一个。
// 只随 request() 发往同源 /api，且不跟随重定向。
const INSTALL = 'money.install', UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/
let install = ''
export function randomId() {
  if (crypto.randomUUID) return crypto.randomUUID()
  const b = crypto.getRandomValues(new Uint8Array(16)) // 局域网 http 没有 randomUUID
  b[6] = b[6] & 15 | 64; b[8] = b[8] & 63 | 128
  return [...b].map(x => x.toString(16).padStart(2, '0')).join('').replace(/^(.{8})(.{4})(.{4})(.{4})/, '$1-$2-$3-$4-')
}
function installId() {
  if (install) return install
  try {
    if (!UUID.test(localStorage.getItem(INSTALL) || '')) localStorage.setItem(INSTALL, randomId())
    install = localStorage.getItem(INSTALL) || '' // 几个标签页同时首次打开时，以最后存下的为准
  } catch { /* 浏览器禁用存储时，只在本页内有效 */ }
  return install ||= randomId()
}

let userId = null            // 当前页锁定的账号，服务端据此拒绝其他标签页换号后的请求
let bookId = 0               // 当前账本，0 是个人账本。只用于账务请求，不落盘
let epoch = 0                // 换号、退出、过期时加一，旧请求的结果从此作废
let issued = 0, issuing = null // 改密和开通会更换会话，同时在途的请求可能带着旧 Cookie
let handlers = { expired() {}, changed() {} }
const never = () => new Promise(() => {})

export function listen(next) { handlers = next; if (channel) channel.onmessage = () => handlers.changed() }
export const bind = id => { userId = id }
export const useBook = id => { bookId = id }
export const currentBook = () => bookId
export function drop() { epoch++; userId = null; bookId = 0 }

async function request(path, options = {}) {
  // book 只由账务请求在发起时给出，重试沿用同一个，不会中途换到别的账本。
  const { method = 'GET', body, book, open = false, user = userId, timeout = 25000, retried = false, issues = false } = options
  const at = epoch, session = issued
  const headers = { 'X-Money-Web': '1', 'X-Money-Install': installId() }
  if (user != null) headers['X-Money-User'] = String(user)
  if (book != null) headers['X-Money-Book'] = String(book)
  const form = body instanceof FormData
  if (body && !form) headers['Content-Type'] = 'application/json'
  let response, data
  try {
    response = await fetch('/api' + path, { method, headers, body: body && !form ? JSON.stringify(body) : body,
      credentials: 'same-origin', cache: 'no-store', redirect: 'error', signal: AbortSignal.timeout(timeout) })
    data = await response.json().catch(() => null)
  } catch {
    if (at !== epoch) return never()
    throw new Error('无法连接账本，请检查网络后重试')
  }
  if (at !== epoch) return never()
  if (response.ok && data !== null) return data
  if (response.status === 401 && !open) {
    if (issuing && !issues) await issuing.catch(() => {})
    if (at !== epoch) return never()
    if (session !== issued && !retried) return request(path, { ...options, user, retried: true })
    handlers.expired()
    return never()
  }
  const message = [data?.detail, data?.message].find(x => typeof x === 'string' && x)
  throw Object.assign(new Error(message || '账本请求失败，请稍后重试'), { status: response.status, data })
}

// 登录类请求会换掉整个浏览器的 Cookie，成功后通知其他标签页重新核对身份。
async function enter(path, body) {
  const result = await request(path, { method: 'POST', body: { ...body, device: DEVICE }, open: true, user: null })
  // 还差二步验证或邀请码时没有换会话，不惊动其他标签页。
  if (!result.challenge) channel?.postMessage('changed')
  return result
}
function reissue(path, body) {
  const work = request(path, { method: 'POST', body: { ...body, device: DEVICE }, issues: true }).then(result => { issued++; return result })
  const settled = work.finally(() => { if (issuing === settled) issuing = null })
  issuing = settled
  return settled
}
const post = (path, body = {}) => request(path, { method: 'POST', body })

// 站点使用元知账号还是本地账号。读不清楚就报错，不猜。
export async function authMode() {
  const mode = await request('/auth/mode', { open: true, user: null, timeout: 10000 })
  if (typeof mode.origo !== 'boolean' || typeof mode.open_signup !== 'boolean') throw new Error('站点返回的信息无法识别')
  return mode
}
export const origoLogin = ({ email, password }) => enter('/auth/email', { email, password })
export const origoMfa = ({ challenge, code }) => enter('/auth/email/mfa', { challenge, code })
export const origoInvite = ({ challenge, invite }) => enter('/auth/email/invite', { challenge, invite })
// 元知密码只发到这里，换回一次性的 proof，随后的操作用它代替密码。
export async function reauth(password, code) {
  const { proof } = await post('/account/reauth', code ? { password, code } : { password })
  if (typeof proof !== 'string' || !proof) throw new Error('身份验证结果无法识别，请重试')
  return proof
}

export const session = () => request('/session', { user: null })
export const login = body => enter('/auth/login', body)
export const legacy = code => enter('/auth/legacy', { code })
export const register = body => enter('/auth/register', body)
export const recover = body => enter('/auth/recover', body)
export const setup = body => reissue('/auth/setup', body)
export const changePassword = body => reissue('/auth/password', body)
export const currentUser = () => userId
// 只退出 id 对应的会话。401 说明它早已失效或浏览器已换成别的账号，不能再替别人退出。
export async function logout(id) {
  await request('/auth/logout', { method: 'POST', body: {}, open: true, user: id, timeout: 8000 })
  channel?.postMessage('changed')
}

export const account = () => request('/account')
export const saveProfile = display_name => post('/account/profile', { display_name })
export const endSession = id => request('/account/sessions/' + id, { method: 'DELETE' })
export async function renameSession(id, name) {
  const { device } = await post(`/account/sessions/${id}/rename`, { device: name })
  if (typeof device !== 'string' || !device) throw new Error('设备名称的保存结果无法识别，请刷新核对')
  return device
}
export const endOthers = () => post('/account/revoke-others')
export const newRecovery = password => post('/account/recovery', { password })
export const newShortcut = password => post('/account/shortcut', { password })
export const endShortcut = password => post('/account/shortcut/revoke', { password })
export async function deleteAccount(password, confirm) {
  await post('/account/delete', { password, confirm })
  channel?.postMessage('changed')
}

export const admin = () => request('/admin')
export const newInvite = password => post('/admin/invites', { password })
export const endInvite = id => request('/admin/invites/' + id, { method: 'DELETE' })
export const setDisabled = (id, disabled, password) => post('/admin/users/' + id, { disabled, password })

const isBook = b => Number.isInteger(b?.id) && b.id >= 0 && typeof b.name === 'string' && b.name !== '' && ['personal', 'company'].includes(b.kind)
export async function books(timeout) {
  const list = await request('/books', { timeout })
  if (!Array.isArray(list) || !list.every(isBook) || !list.some(b => b.id === 0)) throw new Error('账本列表无法识别，请稍后重试')
  return list
}
export async function createBook(name) {
  const book = await post('/books', { name })
  if (!isBook(book) || book.id === 0) throw new Error('新账本的信息无法识别')
  return book
}

// previous 是改名前看到的名字。服务端发现已被别处改过会返回 409，不会覆盖。
export async function renameBook({ id, name: previous }, name) {
  const book = await post(`/books/${id}/rename`, { name, previous })
  if (!isBook(book) || book.id !== id) throw new Error('重命名结果无法识别')
  return book
}

export const agents = () => request('/account/agents')
export const issueAgent = fields => post('/account/agents',fields)
export const revokeAgent = id => request('/account/agents/'+id,{method:'DELETE'})

// 自选的分类图标，按账本区分。icon 传空表示取消自选。
const isIcon = x => typeof x?.name === 'string' && x.name !== '' && typeof x.icon === 'string'
function iconList(list) {
  if (!Array.isArray(list) || !list.every(isIcon)) throw new Error('分类图标无法识别，请稍后重试')
  return list
}
export const categories = async (book = bookId) => iconList(await request('/categories', { book, timeout: 8000 }))
export const saveCategory = async (name, icon, book = bookId) => iconList(await request('/categories', { method: 'PUT', body: { name, icon }, book }))

// 账务请求。编辑和导入传入开始时的账本，其余用当前账本。
export const load = (book = bookId) => request('/entries', { book })
export async function save({ id, version, time, kind, cents, merchant, category, note = '' }, requestId, book = bookId, confirmed = '') {
  const fields = { time, kind, cents, merchant, category, note }
  if (id) return request('/entries/' + id, { method: 'PUT', body: { ...fields, version }, book })
  return request('/entries', { method: 'POST', body: { ...fields, request_id: requestId ?? randomId(), ...(confirmed && { confirmed_duplicate: confirmed }) }, book })
}
// 疑似重复的 409 带有已有流水和确认串，其他 409 返回 null，仍按原来的方式处理。
export function duplicateOf({ status, data }) {
  const entry = data?.duplicate, confirmation = data?.confirmation
  const known = Number.isInteger(entry?.id) && Number.isInteger(entry.cents) && ['kind', 'time', 'merchant'].every(k => typeof entry[k] === 'string')
  return status === 409 && known && typeof confirmation === 'string' && confirmation ? { entry, confirmation } : null
}
export const remove = ({ id, version }, book = bookId) => request(`/entries/${id}?version=${version}`, { method: 'DELETE', book })
export function importFile(file, commit = false, revision, include = [], book = bookId) {
  const body = new FormData()
  body.append('file', file)
  if (revision != null) body.append('revision', String(revision))
  for (const i of include) body.append('include', String(i))
  return request('/import?commit=' + commit, { method: 'POST', body, book })
}
