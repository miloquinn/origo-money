import { $, h, icon, setBusy } from './dom.js';

/* 字段规则与服务端一致，密码保持原样，不去空格。 */
const size = value => [...value].length;
const NAME = /^[A-Za-z0-9][A-Za-z0-9_.-]{2,31}$/;
const plain = { autocapitalize: 'none', spellcheck: 'false', autocorrect: 'off' };
export const username = (fresh = false) => ({
  name: 'username', label: '用户名', autocomplete: 'username', maxlength: 32, trim: true, ...plain,
  hint: fresh && '3 到 32 位字母、数字、点、下划线或短横线，以字母或数字开头，不分大小写。',
  check: v => !v ? '请填写用户名。' : fresh && !NAME.test(v) ? '用户名不符合要求。' : ''
});
export const password = (label = '密码', name = 'password') => ({
  name, label, type: 'password', autocomplete: 'current-password', ...plain, check: v => v ? '' : `请填写${label}。`
});
export const email = value => ({
  name: 'email', label: '元知邮箱', type: 'email', autocomplete: 'username', maxlength: 254, trim: true, value, ...plain,
  check: v => !v ? '请填写元知邮箱。' : /^[^\s@]+@[^\s@]+$/.test(v) ? '' : '邮箱格式不正确。'
});
export const otp = (optional = false) => ({
  name: 'code', label: optional ? '二步验证码（可不填）' : '二步验证码', autocomplete: 'one-time-code', trim: true, ...plain,
  hint: optional && '已开启二步验证时填写。', check: v => optional || v ? '' : '请填写二步验证码。'
});
export const newPassword = (label = '密码', name = 'password') => ({
  ...password(label, name), autocomplete: 'new-password', hint: '12 到 128 个字符，不可与用户名相同。',
  check: v => size(v.trim()) >= 12 && size(v) <= 128 ? '' : `${label}需要 12 到 128 个字符。`
});
export const nickname = (value, optional = false) => ({
  name: 'display_name', label: optional ? '昵称（可不填）' : '昵称', autocomplete: 'nickname', trim: true, value,
  check: v => size(v) > 32 ? '昵称最多 32 个字。' : !optional && !v ? '请填写昵称。' : ''
});
export const deviceName = value => ({
  name: 'device', label: '设备名称', autocomplete: 'off', trim: true, value,
  check: v => !v ? '请填写设备名称。' : size(v) > 32 ? '设备名称最多 32 个字。' : ''
});
export const code = (name, label, extra) => ({
  name, label, type: 'password', autocomplete: 'off', trim: true, ...plain, check: v => v ? '' : `请填写${label}。`, ...extra
});

let serial = 0;
function field({ name, label, hint, check, trim, choices, checks, id = `x-${++serial}`, type = 'text', ...attrs }) {
  const error = h('p', { id: `${id}-error`, class: 'field-error' });
  if (checks) {
    const boxes = checks.map(([key, text, checked]) => {
      const box = h('input', { type: 'checkbox', name: key, checked: Boolean(checked) });
      return { key, box, node: h('label', { class: 'check compact' }, box, h('span', {}, text)) };
    });
    return {
      name, input: boxes[0]?.box,
      read: () => Object.fromEntries(boxes.map(x => [x.key, x.box.checked])),
      valid(value) { const message = check?.(value) || ''; error.textContent = message; return !message; },
      node: h('div', { class: 'field', 'data-field': name }, h('label', {}, label),
        h('div', { class: 'check-grid' }, boxes.map(x => x.node)),
        hint && h('p', { id: `${id}-hint`, class: 'field-hint' }, hint), error)
    };
  }
  const input = choices ? h('select',{id,name},choices.map(([value,label]) => h('option',{value},label))) : h('input', { id, name, type, 'aria-describedby': `${hint ? `${id}-hint ` : ''}${id}-error`, ...attrs });
  const mark = message => {
    error.textContent = message;
    message ? input.setAttribute('aria-invalid', 'true') : input.removeAttribute('aria-invalid');
  };
  input.addEventListener('input', () => mark(''));
  const reveal = type === 'password' && h('button', {
    type: 'button', class: 'text-btn', 'aria-label': `显示${label}`, 'aria-pressed': 'false', 'aria-controls': id,
    onclick: e => {
      const on = input.type === 'password';
      input.type = on ? 'text' : 'password';
      e.currentTarget.textContent = on ? '隐藏' : '显示';
      e.currentTarget.setAttribute('aria-pressed', String(on));
    }
  }, '显示');
  return {
    name, input,
    read: () => trim ? input.value.trim() : input.value,
    valid(value) { const message = check?.(value) || ''; mark(message); return !message; },
    node: h('div', { class: 'field', 'data-field': name }, h('label', { for: id }, label), reveal ? h('div', { class: 'with-action' }, input, reveal) : choices ? h('div', { class: 'select' }, input, icon('down')) : input,
      hint && h('p', { id: `${id}-hint`, class: 'field-hint' }, hint), error)
  };
}

// 登录页和账号弹窗共用。account 让密码管理器知道正在处理哪个账号。
export function buildForm({ id, className, fields = [], account, action, busy = '正在提交', danger, submitId, onsubmit, cancel, setup }) {
  const items = fields.map(field);
  const error = h('p', { class: 'field-error form-error', role: 'alert' });
  const submit = h('button', { id: submitId, type: 'submit', class: `btn primary${danger ? ' danger' : ''}` }, action);
  const back = cancel && h('button', { type: 'button', class: 'btn', onclick: cancel }, '取消');
  const form = h('form', { id, class: className, novalidate: true },
    account && h('input', { type: 'text', autocomplete: 'username', value: account, hidden: true, readonly: true }),
    items.map(x => x.node), error, h('div', { class: 'form-actions' }, back, submit));
  setup?.(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    if (submit.disabled) return;
    error.textContent = '';
    const values = Object.fromEntries(items.map(x => [x.name, x.read()]));
    const bad = items.filter(x => !x.node.hidden && !x.valid(values[x.name]));
    if (bad.length) return bad[0].input.focus();
    form.dataset.busy = ''; if (back) back.disabled = true;
    setBusy(submit, true, busy);
    try { await onsubmit(values); }
    catch (err) {
      error.textContent = err.message || '没有完成，请重试。';
      // 已经用掉的一次性验证码不能再提交。
      for (const x of items) if (err.spent === x.name) x.input.value = '';
    }
    finally {
      delete form.dataset.busy; if (back) back.disabled = false;
      setBusy(submit, false);
      if (form.isConnected && error.textContent) submit.focus();
    }
  });
  return form;
}

/* 账号弹窗 */
const sheet = $('#sheet');
sheet.addEventListener('cancel', e => { if ($('[data-busy]', sheet)) e.preventDefault(); });
sheet.addEventListener('close', () => { if (!sheet.open) { sheet.replaceChildren(); unpin(); } });
// 下拉菜单样式的弹窗：贴在触发按钮下方，点外面关闭。
let anchor = null;
function place() {
  const button = anchor?.();
  if (!button) return;
  const box = button.getBoundingClientRect(), width = Math.min(320, innerWidth - 24);
  sheet.style.setProperty('--menu-width', `${width}px`);
  sheet.style.setProperty('--menu-left', `${Math.max(12, Math.min(box.left, innerWidth - width - 12))}px`);
  sheet.style.setProperty('--menu-top', `${Math.max(12, box.bottom + 6)}px`);
}
function unpin() { anchor = null; sheet.classList.remove('menu'); }
window.addEventListener('resize', place);
// 起点和落点都在外面才关。放在 click 里关，触屏的这一下才不会落到底下的内容上。
const outside = e => { const box = sheet.getBoundingClientRect(); return e.target === sheet && (e.clientX < box.left || e.clientX > box.right || e.clientY < box.top || e.clientY > box.bottom); };
let pressedOutside = false;
sheet.addEventListener('pointerdown', e => { pressedOutside = outside(e); });
sheet.addEventListener('click', e => { if (anchor && pressedOutside && outside(e) && !$('[data-busy]', sheet)) sheet.close(); });
export function openSheet({ title, text, onsubmit, ...form }) {
  unpin();
  const body = buildForm({ ...form, cancel: () => sheet.close(), async onsubmit(values) {
    const done = await onsubmit(values);
    if (body.isConnected) sheet.close();
    await done?.();
  } });
  sheet.replaceChildren(h('h2', { id: 'sheet-title' }, title), text && h('p', { class: 'muted' }, text), body);
  if (!sheet.open) sheet.showModal();
  ($('.field input', sheet) || $('.btn', sheet)).focus();
}

// 自带内容的弹窗。内容里有 data-busy 时不能用 Esc 关闭。
// under 返回触发按钮时，以下拉菜单显示。
export function showSheet(node, under) {
  unpin();
  sheet.replaceChildren(node);
  if (under) { anchor = under; sheet.classList.add('menu'); place(); }
  if (!sheet.open) sheet.showModal();
}
export function closeSheet() { if (sheet.open) sheet.close(); }

/* 只展示一次的码。确认保存前不能关闭，关闭后立即从页面移除。 */
const secret = $('#secret');
let pending = null;
secret.addEventListener('cancel', e => e.preventDefault());
secret.addEventListener('close', () => { if (pending && !secret.open) secret.showModal(); });
window.addEventListener('beforeunload', e => { if (pending) e.preventDefault(); });
function endSecret() {
  pending = null;
  if (secret.open) secret.close();
  secret.replaceChildren();
}
export function showSecret({ title, value, text, confirm = '我已保存好', extraCopy }) {
  return new Promise(resolve => {
    const shown = h('code', { class: 'secret-code', tabindex: '0', 'aria-label': title }, value);
    const status = h('p', { class: 'field-hint', role: 'status' });
    const done = h('button', { type: 'button', class: 'btn primary', disabled: true, onclick: () => { endSecret(); resolve(); } }, '完成');
    const copy = h('button', { type: 'button', class: 'btn', onclick: async () => {
      try { await navigator.clipboard.writeText(value); status.textContent = '已复制。'; }
      catch { getSelection().selectAllChildren(shown); status.textContent = '没有复制成功，已选中，请手动复制。'; }
    } }, '复制');
    const extraBtn = extraCopy && h('button', { type: 'button', class: 'btn', onclick: async () => {
      try { await navigator.clipboard.writeText(extraCopy.value); status.textContent = `已复制${extraCopy.label}。`; }
      catch { status.textContent = '没有复制成功，请手动复制。'; }
    } }, `复制${extraCopy.label}`);
    secret.replaceChildren(h('h2', { id: 'secret-title' }, title), h('p', { class: 'muted' }, text), shown, status,
      h('label', { class: 'check' }, h('input', { type: 'checkbox', onchange: e => { done.disabled = !e.target.checked; } }), h('span', {}, confirm)),
      h('div', { class: 'form-actions' }, extraBtn, copy, done));
    pending = resolve;
    if (!secret.open) secret.showModal();
    copy.focus();
  });
}
export const showRecovery = value => showSecret({
  title: '保存恢复码', value, confirm: '我已离线保存恢复码',
  text: '忘记密码时，只能用它重设。请抄写或存到安全的地方，关闭后不再显示。'
});

export function closeForms() {
  if (sheet.open) sheet.close();
  sheet.replaceChildren();
  endSecret();
}
