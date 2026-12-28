import * as api from './api.js';
import { $, avatar, h, icon, replace, setBusy, tile, toast } from './dom.js';
import { deviceName, newPassword, nickname, openSheet, otp, password, showRecovery, showSecret, username } from './forms.js';
import * as m from './model.js';

const root = $('#account'), side = $('#account-devices'), leave = $('#account-leave');
let agents = null;
let ctx, data = null, failed = '', job = 0;

// ctx: user() / book() / personal() / setUser(user) / refresh() / deleted()
export function setupAccount(context) { ctx = context; $('#export').addEventListener('click', exportEntries); }
export function resetAccount() {
  job++; agents = null; data = null; failed = '';
  root.replaceChildren(); side.replaceChildren(); leave.replaceChildren(); $('#export-error').textContent = '';
  setBusy($('#export'), false);
}

// mark 是行首的图标或头像。
export const row = (mark, title, text, ...controls) => h('div', { class: 'setting' }, mark,
  h('div', {}, h('h3', {}, title), text && h('p', { class: 'muted' }, text)), controls);
export const button = (text, onclick, focus, extra) => h('button', { type: 'button', class: 'btn', data: { focus }, onclick, ...extra }, text);
export const group = (title, ...children) => h('section', { class: 'group' }, h('h2', {}, title), h('div', { class: 'card' }, children));
const editButton = (label, onclick, focus) => h('button', { type: 'button', class: 'icon-btn', title: label, 'aria-label': label, data: { focus }, onclick }, icon('edit'));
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
  if (user.needs_setup) { side.replaceChildren(); leave.replaceChildren(); return replace(root, setupCard()); }
  const name = user.username, role = user.role === 'owner' ? '管理员' : '成员';
  replace(root,
    group('账号',
      h('div', { class: 'setting profile' }, avatar(user.display_name || name),
        h('div', {}, h('h3', {}, user.display_name || name), h('p', { class: 'muted' }, `${name} · ${role}`)), editButton('修改昵称', rename, 'rename')),
      user.origo ? row(tile('lock', 'blue'), '密码', '密码和二步验证在元知账号中心管理。') : [
        row(tile('lock', 'blue'), '密码', '修改后，其他设备需要重新登录。', button('修改', changePassword, 'password', { 'aria-label': '修改密码' })),
        row(tile('key', 'ochre'), '恢复码', '忘记密码时用来重设。', button('重新生成', renewRecovery, 'recovery', { 'aria-label': '重新生成恢复码' }))],
      user.role === 'owner' && row(tile('people', 'sage'), '成员管理', user.origo ? '查看成员，启用或停用账号。' : '邀请成员，启用或停用账号。',
        h('a', { class: 'btn', href: '#admin', data: { focus: 'admin' }, 'aria-label': '管理成员' }, '管理'))),
    data ? [shortcut(), integrations()]
      : failed ? h('div', { class: 'notice error group', role: 'alert' }, h('p', {}, `设备和安全信息没有读出来。${failed}`), h('button', { type: 'button', class: 'text-btn', onclick: loadAccount }, '重试'))
        : h('p', { class: 'muted group', role: 'status' }, '正在读取设备和安全信息'));
  replace(side, data && [devices(), events()]);
  replace(leave, user.role === 'member' && row(tile('trash', 'clay'), user.origo ? '注销记元' : '注销账号',
    user.origo ? '只清除记元里的账本和流水，无法恢复。元知账号不受影响。' : '永久删除账号和全部流水，无法恢复。',
    button('注销', removeAccount, 'delete', { class: 'btn danger-line' })));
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
    list.map(s => { const name = s.device || '未命名设备'; return row(tile(/iphone|ipad|android|手机|平板|快捷/i.test(name) ? 'phone' : 'laptop', s.current ? 'sage' : 'plain'),
      name, `${s.current ? '当前设备，' : ''}${m.stamp(s.created_at)} 登录，${m.stamp(s.expires_at)} 到期`,
      h('div', { class: 'setting-actions' }, editButton(`重命名 ${name}`, () => renameDevice(s), `device:${s.id}`),
        !s.current && button('退出', e => act(e.currentTarget, '正在退出', () => api.endSession(s.id), '该设备已退出', loadAccount), `session:${s.id}`,
          { 'aria-label': `退出 ${name}，${m.stamp(s.created_at)} 登录` }))); }),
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
  return group('快捷指令', row(tile('bolt', 'ochre'), '专用码', on ? `已启用。专用码只能记入${book}，不能查看账本。` : `未启用。生成后可以从 iPhone 快捷指令记账，只记入${book}。`,
    h('div', { class: 'setting-actions' }, on && button('停用', () => confirmed(ctx.user(), {
      title: '停用快捷指令', text: '现有专用码会立即失效。', action: '停用', busy: '正在停用', danger: true,
      async onsubmit(v) { await api.endShortcut(v.password); toast('快捷指令已停用'); return loadAccount; }
    }), 'shortcut-off'),
    button(on ? '重置' : '生成', () => confirmed(ctx.user(), {
      title: on ? '重置专用码' : '生成专用码', text: on ? '旧专用码会立即失效，快捷指令要换成新的。' : '验证密码后生成。', action: on ? '重置' : '生成', busy: '正在生成',
      async onsubmit(v) {
        const { code } = await api.newShortcut(v.password);
        return async () => {
          await showSecret({ title: '快捷指令专用码', value: code, text: '把它填进快捷指令。关闭后不再显示，丢失时可以重置。', confirm: '我已填好或保存' });
          await loadAccount();
        };
      }
    }), 'shortcut-on', { 'aria-label': on ? '重置专用码' : '生成专用码' }))));
}

function events() {
  return group('安全记录', data.events.length
    ? h('ul', { class: 'events' }, data.events.map(e => h('li', {}, h('span', {}, e.action), h('small', { class: 'muted' }, [e.device, m.stamp(e.created_at)].filter(Boolean).join(' · ')))))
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

function grantPeriod(month) {
  if (month === 'all') return '全部时间';
  return month.length === 4 ? `${month}年` : month;
}

function grantRights(a) {
  const tags = [];
  if (a.can_create) tags.push('记账');
  if (a.can_edit) tags.push('改账');
  else if (a.can_categorize) tags.push('改分类');
  if (a.can_delete) tags.push('删除');
  if (a.can_read_notes) tags.push('备注');
  return tags.length ? tags.join(' / ') : '只读';
}

function integrations() {
  const book = ctx.book(), endpoint = location.origin + '/api/agent/v1/mcp';
  const grants = agents?.filter(a => a.all_books || a.book_id === book.id);
  const presets = {
    read: { can_create: false, can_categorize: false, can_edit: false, can_delete: false, can_read_notes: false },
    create: { can_create: true, can_categorize: false, can_edit: false, can_delete: false, can_read_notes: false },
    categorize: { can_create: false, can_categorize: true, can_edit: false, can_delete: false, can_read_notes: false },
    manage: { can_create: true, can_categorize: true, can_edit: true, can_delete: false, can_read_notes: false },
    full: { can_create: true, can_categorize: true, can_edit: true, can_delete: true, can_read_notes: true }
  };
  const nowMonth = m.now().slice(0, 7), nowYear = nowMonth.slice(0, 4);
  function grant() {
    confirmed(ctx.user(), {
      title: '授权智能体', text: '支持 OAuth 的客户端可直接填 MCP 地址点登录；手动发码请按需选择方案。',
      label: '当前记元密码', action: '生成授权码', busy: '正在授权',
      fields: auth => [
        { name: 'name', label: '应用名', placeholder: '例如 Kettu、Claude 或 Gemini', maxlength: 40, trim: true, check: v => !v && '请填写应用名' },
        {
          name: 'mode', label: '授权方案',
          choices: [
            ['readonly', `本月只读（仅「${book.name}」· 本月 · 30 天）`],
            ['daily', '日常记账（全部账本 · 不限时间 · 记账/改账/备注 · 365 天）'],
            ['custom', '自定义范围与权限…']
          ]
        },
        { name: 'book_scope', label: '账本范围', choices: [['single', `仅「${book.name}」`], ['all', '全部账本（个人与公司）']] },
        { name: 'time_scope', label: '时间范围', choices: [['month', '指定月份'], ['year', '指定年份'], ['all', '不限时间（全部流水）']] },
        { name: 'month', label: '可访问月份', type: 'month', value: nowMonth, trim: true, check: v => !/^[1-9]\d{3}-(0[1-9]|1[0-2])$/.test(v) && '请填写有效月份（YYYY-MM）' },
        { name: 'year', label: '可访问年份', type: 'number', value: nowYear, min: 1000, max: 9999, check: v => !/^[1-9]\d{3}$/.test(v) && '请填写四位年份' },
        {
          name: 'preset', label: '权限预设',
          choices: [
            ['read', '只读（查询汇总、明细与待收款）'],
            ['create', '记账（查询 + 新增流水）'],
            ['categorize', '整理分类（查询 + 批量改分类）'],
            ['manage', '记账与改账（新增 + 分类 + 修改 + 确认到账）'],
            ['full', '完全读写（含删除与备注）'],
            ['custom', '自定义细项']
          ]
        },
        {
          name: 'perms', label: '具体权限',
          checks: [
            ['can_create', '新增流水', false],
            ['can_categorize', '整理分类', false],
            ['can_edit', '修改流水与确认到账', false],
            ['can_delete', '软删除流水', false],
            ['can_read_notes', '读取和修改备注', false]
          ],
          hint: '所有写操作默认先预览，提交后记入安全日志；修改流水包含整理分类权限。'
        },
        { name: 'hours', label: '有效期', choices: [[24, '24 小时'], [168, '7 天'], [720, '30 天'], [2160, '90 天'], [8760, '365 天']] },
        ...auth
      ],
      setup(form) {
        const modeSel = form.querySelector('[name=mode]');
        const bookSel = form.querySelector('[name=book_scope]');
        const timeSel = form.querySelector('[name=time_scope]');
        const hoursSel = form.querySelector('[name=hours]');
        const presetSel = form.querySelector('[name=preset]');
        const monthWrap = form.querySelector('[data-field=month]');
        const yearWrap = form.querySelector('[data-field=year]');
        const advancedWraps = ['book_scope', 'time_scope', 'month', 'year', 'preset', 'perms', 'hours']
          .map(k => form.querySelector(`[data-field=${k}]`));
        const boxes = Object.fromEntries(
          ['can_create', 'can_categorize', 'can_edit', 'can_delete', 'can_read_notes']
            .map(k => [k, form.querySelector(`input[name=${k}]`)])
        );
        const syncTime = () => {
          const custom = modeSel.value === 'custom';
          monthWrap.hidden = !custom || timeSel.value !== 'month';
          yearWrap.hidden = !custom || timeSel.value !== 'year';
        };
        const applyPreset = () => {
          const p = presets[presetSel.value];
          if (!p) return;
          for (const [k, v] of Object.entries(p)) boxes[k].checked = v;
        };
        const syncMode = () => {
          const mode = modeSel.value;
          const custom = mode === 'custom';
          for (const el of advancedWraps) el.hidden = !custom;
          if (mode === 'readonly') {
            bookSel.value = 'single';
            timeSel.value = 'month';
            form.querySelector('[name=month]').value = nowMonth;
            presetSel.value = 'read';
            applyPreset();
            hoursSel.value = '720';
          } else if (mode === 'daily') {
            bookSel.value = 'all';
            timeSel.value = 'all';
            presetSel.value = 'custom';
            boxes.can_create.checked = true;
            boxes.can_categorize.checked = true;
            boxes.can_edit.checked = true;
            boxes.can_delete.checked = false;
            boxes.can_read_notes.checked = true;
            hoursSel.value = '8760';
          }
          syncTime();
        };
        modeSel.addEventListener('change', syncMode);
        timeSel.addEventListener('change', syncTime);
        presetSel.addEventListener('change', applyPreset);
        for (const [key, box] of Object.entries(boxes)) {
          box.addEventListener('change', () => {
            if (key === 'can_edit' && box.checked) boxes.can_categorize.checked = true;
            if (key === 'can_categorize' && !box.checked) boxes.can_edit.checked = false;
            const match = Object.entries(presets).find(([, p]) =>
              Object.entries(p).every(([k, v]) => boxes[k].checked === v)
            );
            presetSel.value = match ? match[0] : 'custom';
          });
        }
        syncMode();
      },
      async onsubmit({ mode: _mode, book_scope, time_scope, month, year, preset: _preset, perms, hours, ...fields }) {
        const all_books = book_scope === 'all';
        if (!all_books && ctx.book().id !== book.id) throw new Error('账本已切换，请重新授权');
        const period = time_scope === 'all' ? 'all' : time_scope === 'year' ? year : month;
        const payload = {
          ...fields,
          book_id: all_books ? 0 : book.id,
          all_books,
          month: period,
          hours: Number(hours),
          can_create: Boolean(perms.can_create),
          can_categorize: Boolean(perms.can_categorize || perms.can_edit),
          can_edit: Boolean(perms.can_edit),
          can_delete: Boolean(perms.can_delete),
          can_read_notes: Boolean(perms.can_read_notes)
        };
        const key = await api.issueAgent(payload);
        const scopeText = `${all_books ? '全部账本' : book.name} · ${grantPeriod(period)} · ${grantRights(payload)}`;
        return async () => {
          await showSecret({
            title: '智能体授权码',
            value: key.token,
            extraCopy: { label: ' Bearer 头', value: `Bearer ${key.token}` },
            text: `${scopeText}。可直接填进 Authorization 或 Bearer Token 栏。只显示这一次。`
          });
          await loadAccount();
        };
      }
    });
  }
  return group('智能体',
    row(tile('link', 'teal'), 'MCP 地址', `${endpoint}（支持 OAuth 一键登录）`, button('复制', async () => { try { await navigator.clipboard.writeText(endpoint); toast('地址已复制'); } catch { toast('请手动复制地址'); } }, 'endpoint', { 'aria-label': '复制 MCP 地址' })),
    row(tile('key', 'ochre'), '访问授权', grants ? (grants.length ? `“${book.name}”及全账本有效授权如下。` : `“${book.name}”还没有授权。`) : '授权列表未能加载，请刷新。', button('新建', grant, 'grant', { 'aria-label': '新建授权' })),
    ...(grants || []).map(a => row(tile('spark', 'plum'), a.name,
      `${a.all_books ? '全部账本 · ' : ''}${grantPeriod(a.month)} · ${grantRights(a)} · ${new Date(a.expires_at * 1000).toLocaleString('zh-CN')} 到期`,
      button('撤销', e => act(e.currentTarget, '正在撤销', () => api.revokeAgent(a.id), '授权已撤销', loadAccount), 'agent' + a.id, { 'aria-label': '撤销 ' + a.name }))));
}
