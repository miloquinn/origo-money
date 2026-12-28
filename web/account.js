import * as api from './api.js';
import { $, h, replace, setBusy, toast } from './dom.js';
import { deviceName, newPassword, nickname, openSheet, otp, password, showRecovery, showSecret, username } from './forms.js';
import * as m from './model.js';

const root = $('#account'), leave = $('#account-leave');
let agents = null;
let ctx, data = null, failed = '', job = 0;

// ctx: user() / book() / personal() / setUser(user) / refresh() / deleted()
export function setupAccount(context) { ctx = context; $('#export').addEventListener('click', exportEntries); }
export function resetAccount() {
  job++; agents = null; data = null; failed = '';
  root.replaceChildren(); leave.replaceChildren(); $('#export-error').textContent = '';
  setBusy($('#export'), false);
}

export const row = (title, text, ...controls) => h('div', { class: 'setting' },
  h('div', {}, h('h3', {}, title), text && h('p', { class: 'muted' }, text)), controls);
export const button = (text, onclick, focus, extra) => h('button', { type: 'button', class: 'btn', data: { focus }, onclick, ...extra }, text);
export const group = (title, ...children) => h('section', { class: 'group' }, h('h2', {}, title), children);
// 列表里的直接操作：完成后刷新，失败用提示说明。
export async function act(target, label, work, message, after) {
  setBusy(target, true, label);
  try { await work(); toast(message); await after(); }
  catch (err) { toast(err.message || '没有完成，请重试。'); }
  finally { setBusy(target, false); }
}

export async function loadAccount() {
  if (ctx.user().needs_setup) return draw();
  const mine = ++job;
  draw();
  try {
    const [next, grants] = await Promise.all([api.account(),api.agents().catch(()=>null)]);
    if (mine !== job) return;
    agents=grants; data = next; failed = '';
    ctx.setUser(next.user);
  } catch (err) {
    if (mine !== job) return;
    failed = err.message;
  }
  draw();
}

function draw() {
  const user = ctx.user();
  if (user.needs_setup) { leave.replaceChildren(); return replace(root, setupCard()); }
  const name = user.username, role = user.role === 'owner' ? '管理员' : '成员';
  replace(root,
    user.origo ? group('账号',
      row('元知邮箱', name),
      row('账本昵称', `${user.display_name} · ${role}`, button('修改昵称', rename, 'rename')),
      row('密码', '密码和二步验证在元知账号中心管理。'),
      user.role === 'owner' && row('成员管理', '查看成员，启用或停用账号。', h('a', { class: 'btn', href: '#admin', data: { focus: 'admin' } }, '管理成员')))
    : group('账号',
      row(user.display_name, `${name} · ${role}`, button('修改昵称', rename, 'rename')),
      row('密码', '修改后，其他设备需要重新登录。', button('修改密码', changePassword, 'password')),
      row('恢复码', '忘记密码时用来重设。重新生成后，旧恢复码失效。', button('重新生成', renewRecovery, 'recovery')),
      user.role === 'owner' && row('成员管理', '邀请成员，启用或停用账号。', h('a', { class: 'btn', href: '#admin', data: { focus: 'admin' } }, '管理成员'))),
    data ? [integrations(),devices(), shortcut(), events()]
      : failed ? h('div', { class: 'notice error group', role: 'alert' }, h('p', {}, `设备和安全信息没有读出来。${failed}`), h('button', { type: 'button', class: 'text-btn', onclick: loadAccount }, '重试'))
        : h('p', { class: 'muted group', role: 'status' }, '正在读取设备和安全信息'));
  replace(leave, user.role === 'member' && row(user.origo ? '注销记元' : '注销账号',
    user.origo ? '只清除记元里的账本和流水，无法恢复。元知账号不受影响。' : '永久删除账号和全部流水，无法恢复。',
    button(user.origo ? '注销记元' : '注销账号', removeAccount, 'delete', { class: 'btn danger-line' })));
}

function setupCard() {
  return h('section', { class: 'panel setup-card' }, h('h2', {}, '设置登录账号'),
    h('p', { class: 'muted' }, '你正在用旧访问码。设置用户名和密码后，原有流水全部保留，旧访问码永久失效，其他设备改用新账号登录。'),
    h('button', { id: 'setup-open', type: 'button', class: 'btn primary', onclick: setup }, '开始设置'));
}
function setup() {
  openSheet({
    title: '设置登录账号', text: '原账本会归到这个账号。', action: '完成设置', busy: '正在设置',
    fields: [username(true), nickname('', true), newPassword()],
    async onsubmit({ display_name, ...values }) {
      const result = await api.setup(display_name ? { ...values, display_name } : values);
      return async () => {
        await showRecovery(result.recovery_code);
        ctx.setUser(result.user);
        toast('登录账号已设置');
        await loadAccount();
      };
    }
  });
}

function rename() {
  openSheet({
    title: '修改昵称', action: '保存', busy: '正在保存', fields: [nickname(ctx.user().display_name)],
    async onsubmit({ display_name }) {
      const { user } = await api.saveProfile(display_name);
      ctx.setUser(user); draw(); toast('昵称已修改');
    }
  });
}
function changePassword() {
  openSheet({
    title: '修改密码', text: '其他设备会退出登录。', action: '修改密码', busy: '正在修改', account: ctx.user().username,
    fields: [password('当前密码'), newPassword('新密码', 'new_password')],
    async onsubmit(values) { await api.changePassword(values); toast('密码已修改'); return loadAccount; }
  });
}
// 需要密码确认的操作。fields 决定密码字段放在哪里。
// 元知账号每次提交都先换一个新的 proof，onsubmit 收到的 password 就是它，原密码和验证码不再往下传。
export function confirmed(user, { label = '当前密码', fields = auth => auth, onsubmit, ...options }) {
  if (!user.origo) return openSheet({ account: user.username, ...options, fields: fields([password(label)]), onsubmit });
  openSheet({
    account: user.username, ...options, fields: fields([password('元知账号密码'), otp(true)]),
    async onsubmit({ password: secret, code, ...values }) {
      const proof = await api.reauth(secret, code);
      try { return await onsubmit({ ...values, password: proof }); }
      catch (err) { throw Object.assign(err, { spent: 'code' }); }
    }
  });
}
function renewRecovery() {
  confirmed(ctx.user(), {
    title: '重新生成恢复码', text: '旧恢复码会立即失效。', action: '重新生成', busy: '正在生成',
    async onsubmit(v) { const { recovery_code } = await api.newRecovery(v.password); return async () => { await showRecovery(recovery_code); await loadAccount(); }; }
  });
}

function devices() {
  const others = data.sessions.filter(s => !s.current);
  const list = [...data.sessions].sort((a, b) => b.current - a.current || b.created_at - a.created_at);
  return group('登录设备',
    list.map(s => row(s.device || '未命名设备', `${m.stamp(s.created_at)} 登录，${m.stamp(s.expires_at)} 到期`,
      h('div', { class: 'setting-actions' }, s.current && h('span', { class: 'tag' }, '当前设备'),
        button('重命名', () => renameDevice(s), `device:${s.id}`, { 'aria-label': `重命名 ${s.device || '未命名设备'}` }),
        !s.current && button('退出', e => act(e.currentTarget, '正在退出', () => api.endSession(s.id), '该设备已退出', loadAccount), `session:${s.id}`,
          { 'aria-label': `退出 ${s.device || '未命名设备'}，${m.stamp(s.created_at)} 登录` })))),
    others.length > 0 && h('div', { class: 'group-end' }, button('退出其他全部设备', endOthers, 'others')));
}
function renameDevice({ id, device }) {
  openSheet({
    title: '重命名设备', text: '流水会用这个名称标明来自哪台设备。', action: '保存', busy: '正在保存', fields: [deviceName(device)],
    async onsubmit(values) {
      const name = await api.renameSession(id, values.device);
      const session = data?.sessions.find(s => s.id === id);
      if (session) { session.device = name; draw(); }
      toast('设备已重命名');
      return () => Promise.all([loadAccount(), ctx.refresh()]);
    }
  });
}
function endOthers() {
  openSheet({
    title: '退出其他全部设备', text: '当前设备保持登录，其他设备需要重新输入密码。', action: '全部退出', busy: '正在退出',
    async onsubmit() { await api.endOthers(); toast('其他设备已退出'); return loadAccount; }
  });
}

function shortcut() {
  const on = data.shortcut_enabled, book = `“${ctx.personal()}”`;
  return group('快捷指令', row('专用码', on ? `已启用。专用码只能记入${book}，不能查看账本。` : `未启用。生成后可以从 iPhone 快捷指令记账，只记入${book}。`,
    h('div', { class: 'setting-actions' }, on && button('停用', () => confirmed(ctx.user(), {
      title: '停用快捷指令', text: '现有专用码会立即失效。', action: '停用', busy: '正在停用', danger: true,
      async onsubmit(v) { await api.endShortcut(v.password); toast('快捷指令已停用'); return loadAccount; }
    }), 'shortcut-off'),
    button(on ? '重置专用码' : '生成专用码', () => confirmed(ctx.user(), {
      title: on ? '重置专用码' : '生成专用码', text: on ? '旧专用码会立即失效，快捷指令要换成新的。' : '验证密码后生成。', action: on ? '重置' : '生成', busy: '正在生成',
      async onsubmit(v) {
        const { code } = await api.newShortcut(v.password);
        return async () => {
          await showSecret({ title: '快捷指令专用码', value: code, text: '把它填进快捷指令。关闭后不再显示，丢失时可以重置。', confirm: '我已填好或保存' });
          await loadAccount();
        };
      }
    }), 'shortcut-on'))));
}

function events() {
  return group('安全记录', data.events.length
    ? h('ul', { class: 'events' }, data.events.map(e => h('li', {}, h('span', {}, e.action), h('span', { class: 'muted' }, [e.device, m.stamp(e.created_at)].filter(Boolean).join(' · ')))))
    : h('p', { class: 'muted' }, '还没有记录。'));
}

function removeAccount() {
  const user = ctx.user();
  confirmed(user, {
    title: user.origo ? '注销记元' : '注销账号', action: '永久注销', busy: '正在注销', danger: true,
    text: user.origo ? '只清除记元里的账本和流水，无法恢复。元知账号和其他元知服务不受影响。需要留底请先导出。' : '账号和全部流水会永久删除，无法恢复。需要留底请先导出。',
    fields: auth => [...auth, { name: 'confirm', label: '输入“注销账号”确认', autocomplete: 'off', trim: true, check: v => v === '注销账号' ? '' : '请输入“注销账号”四个字。' }],
    async onsubmit(v) { await api.deleteAccount(v.password, v.confirm); return ctx.deleted; }
  });
}

async function exportEntries(e) {
  const target = e.currentTarget, error = $('#export-error'), user = ctx.user(), book = ctx.book();
  error.textContent = '';
  setBusy(target, true, '正在导出');
  try {
    const entries = await api.load(book.id);
    const text = JSON.stringify({ exported_at: `${m.now()}+08:00`, username: user.username, display_name: user.display_name, book, entries }, null, 2);
    const url = URL.createObjectURL(new Blob([text], { type: 'application/json' }));
    h('a', { href: url, download: `账本-${book.kind === 'company' ? `${book.name.replace(/[\\/:*?"<>|\s]+/g, '_')}-` : ''}${m.today()}.json` }).click();
    setTimeout(() => URL.revokeObjectURL(url), 10000);
    toast(`已导出 ${entries.length} 笔流水`);
  } catch (err) { error.textContent = err.message || '没有导出成功，请重试。'; }
  finally { setBusy(target, false); }
}

function integrations() {
  const book=ctx.book(), endpoint=location.origin+'/api/agent/v1/mcp';
  const grants=agents?.filter(a=>a.book_id===book.id);
  const rights=['只读','整理分类','修改流水'];
  function grant() {
    confirmed(ctx.user(), {
      title:'授权智能体', text:'仅限「'+book.name+'」的一个月。请给每个智能体单独发码，切勿分享登录密码。',
      label:'当前记元密码',action:'生成授权码',busy:'正在授权',
      fields:auth=>[
        {name:'name',label:'应用名',placeholder:'例如 MUSE 或 Gemini',maxlength:40,trim:true,check:v=>!v&&'请填写应用名'},
        {name:'month',label:'可访问月份',type:'month',value:m.now().slice(0,7),check:v=>!/^\d{4}-\d{2}$/.test(v)&&'请填写月份'},
        {name:'permission',label:'权限',choices:rights.map((label,i)=>[String(i),label]),hint:'整理分类允许批量修改。修改流水还允许更改金额、商户、类型和时间。均不能删除。'},
        {name:'hours',label:'有效期',choices:[[24,'24 小时'],[168,'7 天'],[720,'30 天']]},
        ...auth
      ],
      async onsubmit({permission,hours,...fields}) {
        if(ctx.book().id!==book.id) throw new Error('账本已切换，请重新授权');
        const key=await api.issueAgent({...fields,book_id:book.id,hours:Number(hours),can_categorize:permission!=='0',can_edit:permission==='2'});
        return async()=>{
          await showSecret({title:'智能体授权码',value:key.token,text:book.name+' · '+fields.month+' · '+rights[permission]+'。把此码填入智能体的 Bearer Token 栏。只显示这一次。'});
          await loadAccount();
        };
      }
    });
  }
  return group('智能体 · MCP',
    row(book.name,'Streamable HTTP · '+endpoint,button('复制地址',async()=>{try {await navigator.clipboard.writeText(endpoint);toast('地址已复制');}catch{toast('请手动复制地址');}},'endpoint')),
    row('访问授权',grants?(grants.length?'仅列出当前账本的有效授权。':'当前账本还没有有效授权。'):'授权列表未能加载，请刷新。',button('新建授权',grant,'grant')),
    ...(grants||[]).map(a=>row(a.name,a.month+' · '+rights[a.can_edit?2:a.can_categorize?1:0]+' · '+new Date(a.expires_at*1000).toLocaleString('zh-CN')+' 到期',
      button('撤销', e=>act(e.currentTarget,'正在撤销',()=>api.revokeAgent(a.id),'授权已撤销',loadAccount),'agent'+a.id))));
}
