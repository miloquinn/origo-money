import * as api from './api.js';
import { act, button, confirmed, group, row } from './account.js';
import { $, avatar, h, replace, tile, toast } from './dom.js';
import { showSecret } from './forms.js';
import * as m from './model.js';

const root = $('#admin');
let ctx, data = null, openSignup = false, failed = '', job = 0;

// ctx: user()
export function setupAdmin(context) { ctx = context; }
export function resetAdmin() { job++; data = null; failed = ''; root.replaceChildren(); }

export async function loadAdmin() {
  const mine = ++job;
  draw();
  try { const [next, mode] = await Promise.all([api.admin(), api.authMode()]); if (mine !== job) return; data = next; openSignup = mode.open_signup; failed = ''; }
  catch (err) { if (mine !== job) return; failed = err.message; }
  draw();
}

function draw() {
  replace(root,
    failed && h('div', { class: 'notice error', role: 'alert' }, h('p', {}, `成员信息没有读出来。${failed}`), h('button', { type: 'button', class: 'text-btn', onclick: loadAdmin }, '重试')),
    data ? [!openSignup && invites(), members()] : !failed && h('p', { class: 'muted', role: 'status' }, '正在读取成员'));
}

function invites() {
  const now = Date.now() / 1000;
  const list = [...data.invites].sort((a, b) => b.id - a.id);
  return group('邀请码',
    row(tile('ticket', 'ochre'), '邀请新成员', '每个邀请码只能注册一次，7 天内有效。', button('生成邀请码', invite, 'invite', { class: 'btn primary' })),
    list.map(i => {
      const state = i.used ? '已使用' : i.revoked ? '已作废' : i.expires_at <= now ? '已过期' : '';
      return row(tile('ticket'), `邀请码 ${i.id}`, `${m.stamp(i.expires_at)} 到期`, state ? h('span', { class: 'tag' }, state)
        : button('作废', e => act(e.currentTarget, '正在作废', () => api.endInvite(i.id), '邀请码已作废', loadAdmin), `invite:${i.id}`, { 'aria-label': `作废邀请码 ${i.id}` }));
    }));
}
function invite() {
  confirmed(ctx.user(), {
    title: '生成邀请码', text: '验证你的密码后生成。', action: '生成', busy: '正在生成',
    async onsubmit(v) {
      const result = await api.newInvite(v.password);
      return async () => {
        await showSecret({ title: '邀请码', value: result.invite, text: `私下发给要邀请的人，${m.stamp(result.expires_at)} 前有效。关闭后不再显示。`, confirm: '我已复制或发送' });
        await loadAdmin();
      };
    }
  });
}

function members() {
  return group('成员', h('p', { class: 'muted card-note' }, '每位成员的账本相互独立，管理员也看不到成员的流水。'),
    data.users.map(u => row(avatar(u.display_name || u.username, u.disabled ? 'plain' : u.role === 'owner' ? 'clay' : 'teal'), u.display_name || u.username, `${u.username} · ${m.stamp(u.created_at).slice(0, 10)} 注册`,
      u.disabled && h('span', { class: 'tag off' }, '已停用'),
      u.role === 'owner' ? h('span', { class: 'tag' }, '管理员')
        : button(u.disabled ? '启用' : '停用', () => toggle(u), `user:${u.id}`, { 'aria-label': `${u.disabled ? '启用' : '停用'} ${u.username}` }))));
}
function toggle(u) {
  const verb = u.disabled ? '启用' : '停用', name = u.display_name || u.username;
  confirmed(ctx.user(), {
    title: `${verb}“${name}”`, text: u.disabled ? '启用后，这位成员可以重新登录。' : '停用后，该成员的设备会退出，快捷指令专用码失效。流水会保留。',
    action: verb, busy: `正在${verb}`, danger: !u.disabled,
    async onsubmit(v) { await api.setDisabled(u.id, !u.disabled, v.password); toast(`已${verb}`); return loadAdmin; }
  });
}
