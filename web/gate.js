import * as api from './api.js';
import { $, h, replace } from './dom.js';
import { buildForm, code, email, newPassword, nickname, otp, password, username } from './forms.js';

const root = $('#login');
// 自建站点的本地账号。
const LOCAL = {
  login: {
    title: '记元', text: '登录后查看流水。', action: '登录', busy: '正在登录',
    fields: () => [username(), password()], send: v => api.login(v)
  },
  register: {
    title: '注册账号', text: '需要管理员给你的一次性邀请码。注册后有一份独立账本。', action: '注册', busy: '正在注册',
    fields: () => [code('invite', '邀请码'), username(true), nickname('', true), newPassword()],
    send: ({ display_name, ...v }) => api.register(display_name ? { ...v, display_name } : v)
  },
  recover: {
    title: '重设密码', text: '使用保存的恢复码。重设后，所有设备会退出，快捷指令专用码也会失效。', action: '重设密码', busy: '正在重设',
    fields: () => [username(), code('recovery_code', '恢复码'), newPassword('新密码')], send: v => api.recover(v)
  },
  legacy: {
    title: '使用旧访问码', text: '只用于还没有设置登录账号的原账本。', action: '进入账本', busy: '正在验证', submitId: 'login-submit',
    fields: () => [code('token', '个人访问码', { id: 'token' })], send: v => api.legacy(v.token)
  }
};
let entered, job = 0;
export function setupGate(done) { entered = done; }
export function clearGate() { job++; root.replaceChildren(); }

const link = (id, text, onclick) => h('button', { id, type: 'button', class: 'text-btn', onclick }, text);

// retry 是已建好的“重试退出”按钮，重绘时沿用同一个，不丢提交状态。
function draw({ name, title, text, fields, action, busy, submitId, links, submit }, { hint, retry } = {}) {
  const nav = links.length > 0 && h('div', { class: 'gate-links' }, links);
  const lock = on => { for (const node of [nav, retry]) if (node) node.inert = on; };
  replace(root, h('div', { class: 'gate-box' },
    h('h1', {}, title), h('p', { id: 'login-hint', class: 'muted', role: hint ? 'status' : null }, hint || text), retry,
    buildForm({ id: `${name}-form`, fields, action, busy, submitId: submitId || `${name}-submit`,
      onsubmit: async values => {
        lock(true);
        try { await submit(values); } finally { lock(false); }
      } }), nav));
  document.title = `${name === 'login' ? '登录' : title} · 记元`;
  $('input', root).focus();
}

function drawLocal(name, options) {
  const now = LOCAL[name];
  const to = (next, text) => link(`to-${next}`, text, () => drawLocal(next));
  draw({
    ...now, name, fields: now.fields(),
    links: name === 'login' ? [to('register', '用邀请码注册'), to('recover', '忘记密码'), to('legacy', '使用旧访问码')] : [to('login', '返回登录')],
    submit: async values => entered(await now.send(values))
  }, options);
}

/* 元知账号。challenge 只存在于当前表单的闭包里，返回、换号或离开时随表单一起丢弃。 */
function drawOrigo(address = '', options) {
  draw({
    name: 'login', title: '记元', text: '使用元知账号的邮箱和密码登录。', action: '登录', busy: '正在登录', links: [],
    fields: [email(address), { ...password(), hint: '忘记密码时，请到元知账号中心重设。' }],
    submit: async values => advance(await api.origoLogin(values), values.email)
  }, options);
}
function advance(result, address) {
  const { challenge } = result;
  const wants = flag => result[flag] === true && typeof challenge === 'string' && challenge !== '';
  const links = [link('to-login', '返回登录', () => drawOrigo(address))];
  if (wants('mfa_required')) return draw({
    name: 'mfa', title: '二步验证', text: `${address} 已开启二步验证，请输入验证码。`, action: '验证', busy: '正在验证', links,
    fields: [otp()], submit: async v => advance(await api.origoMfa({ challenge, code: v.code }), address)
  });
  if (wants('invite_required')) return draw({
    name: 'invite', title: '填写邀请码', text: `${address} 第一次使用记元，需要管理员给你的邀请码。`, action: '进入记元', busy: '正在验证', links,
    fields: [code('invite', '邀请码')], submit: async v => advance(await api.origoInvite({ challenge, invite: v.invite }), address)
  });
  if (!result.user) throw new Error('登录结果无法识别，请稍后重试。');
  return entered(result);
}

// 先确认站点用哪种账号，再显示表单。确认之前没有任何输入框，密码不会投错地方。
export async function showGate({ hint, retry } = {}) {
  const again = retry && h('button', { id: 'logout-retry', type: 'button', class: 'btn', onclick: retry }, '重试退出');
  const wait = (...children) => replace(root, h('div', { class: 'gate-box' },
    h('h1', {}, '记元'), hint && h('p', { id: 'login-hint', class: 'muted', role: 'status' }, hint), again, children));
  document.title = '登录 · 记元';
  const load = async () => {
    const mine = ++job;
    wait(h('p', { class: 'muted', role: 'status' }, '正在确认登录方式'));
    let mode;
    try { mode = await api.authMode(); }
    catch (err) {
      if (mine !== job) return;
      wait(h('div', { class: 'notice error', role: 'alert' }, h('p', {}, `登录方式没有读出来。${err.message}`)),
        h('button', { id: 'mode-retry', type: 'button', class: 'btn primary', onclick: load }, '重试'));
      return $('#mode-retry').focus();
    }
    if (mine !== job) return;
    const options = { hint, retry: again };
    if (mode.origo) drawOrigo('', options); else drawLocal('login', options);
  };
  await load();
}
