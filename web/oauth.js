import { $, h, icon, tile, avatar, setBusy } from './dom.js';
import * as m from './model.js';

const root = $('#oauth-root');
const params = new URLSearchParams(location.search);
const clientId = params.get('client_id') || '';
const redirectUri = params.get('redirect_uri') || '';
const codeChallenge = params.get('code_challenge') || '';
const codeChallengeMethod = params.get('code_challenge_method') || '';
const state = params.get('state');
const resource = params.get('resource');

let loginPath = '/app/';
let waitingLogin = false;

function denyUrl() {
  const u = new URL(redirectUri);
  u.searchParams.set('error', 'access_denied');
  if (state !== null) u.searchParams.set('state', state);
  return u.toString();
}

const logo = () => h('img', { class: 'oauth-logo', src: '/icon.svg', alt: '', width: 52, height: 52 });
const head = (mark, title, ...detail) => h('header', { class: 'oauth-head' }, h('div', { class: 'oauth-link' }, mark), h('h1', {}, title), detail);

function showError(msg) {
  waitingLogin = false;
  root.replaceChildren(
    head([logo(), tile('alert', 'clay')], '无法完成授权', h('p', { class: 'field-error', role: 'alert' }, msg))
  );
}

function showLoginPrompt(title = '先登录记元', detail = '当前浏览器还没有登录记元账号。点击下方登录完成后，回到本页即可一键授权。') {
  waitingLogin = true;
  const loginBtn = h('a', { class: 'btn primary', href: loginPath, target: '_blank', rel: 'noopener' }, '去登录记元');
  const retryBtn = h('button', { type: 'button', class: 'btn', onclick: init }, '我已登录，继续');
  root.replaceChildren(
    head([logo(), tile('lock', 'clay')], title, h('p', { class: 'muted' }, detail)),
    h('div', { class: 'oauth-actions' }, retryBtn, loginBtn)
  );
}

function renderConsent(user, client, bookList) {
  waitingLogin = false;
  const name = user.display_name || user.username;
  const nowMonth = m.thisMonth(), nowYear = nowMonth.slice(0, 4);
  const modes = [
    ['daily', 'edit', 'clay', '日常记账', '查看、新增和修改全部账本的流水与备注，不能删除。365 天有效。'],
    ['readonly', 'ledger', 'blue', '本月只读', '只看个人账本本月的流水，看不到备注。30 天有效。'],
    ['custom', 'settings', 'plum', '自定义', '自己选账本、时间、权限和有效期。']
  ];
  const radioInputs = {};
  const modeGroup = h('div', { class: 'oauth-modes', role: 'radiogroup', 'aria-label': '授权方式' }, modes.map(([val, glyph, tone, title, desc]) => {
    const input = h('input', { type: 'radio', name: 'mode', value: val, checked: val === 'daily' });
    radioInputs[val] = input;
    return h('label', { class: 'oauth-mode' },
      tile(glyph, tone),
      h('span', { class: 'oauth-mode-text' },
        h('strong', {}, title, val === 'daily' && h('em', { class: 'oauth-pick' }, '推荐')),
        h('small', { class: 'muted' }, desc)),
      input
    );
  }));

  const bookSel = h('select', { name: 'book_scope' }, [
    h('option', { value: 'all', selected: true }, '全部账本'),
    ...bookList.map(b => h('option', { value: String(b.id) }, `仅「${b.name}」`))
  ]);
  const timeSel = h('select', { name: 'time_scope' }, [
    h('option', { value: 'all', selected: true }, '不限时间'),
    h('option', { value: 'month' }, '指定月份'),
    h('option', { value: 'year' }, '指定年份')
  ]);
  const monthInput = h('input', { type: 'month', name: 'month', value: nowMonth, placeholder: 'YYYY-MM' });
  const yearInput = h('input', { type: 'number', name: 'year', value: nowYear, min: 1000, max: 9999 });
  const row = (label, control, props) => h('label', { class: 'oauth-row', ...props }, h('span', {}, label), control);
  const pick = select => h('span', { class: 'oauth-select' }, select, icon('down'));
  const monthField = row('月份', monthInput, { hidden: true });
  const yearField = row('年份', yearInput, { hidden: true });

  const permDefs = [
    ['can_create', '新增流水', true],
    ['can_categorize', '整理分类', true],
    ['can_edit', '修改流水和确认到账', true],
    ['can_read_notes', '读取和修改备注', true],
    ['can_delete', '删除流水', false]
  ];
  const permBoxes = {};
  const permRows = permDefs.map(([key, label, def]) => {
    const box = h('input', { type: 'checkbox', role: 'switch', class: 'switch', name: key, checked: def });
    permBoxes[key] = box;
    return row(label, box);
  });
  const hoursSel = h('select', { name: 'hours' }, [
    [24, '24 小时'], [168, '7 天'], [720, '30 天'], [2160, '90 天'], [8760, '365 天']
  ].map(([v, label]) => h('option', { value: String(v), selected: v === 8760 }, label)));

  const customBox = h('div', { class: 'oauth-custom', hidden: true },
    h('div', { class: 'oauth-rows' },
      row('账本', pick(bookSel)),
      row('时间', pick(timeSel)),
      monthField,
      yearField,
      row('有效期', pick(hoursSel))),
    h('div', { class: 'oauth-perms', role: 'group', 'aria-label': '允许的操作' },
      h('p', { class: 'field-hint' }, '始终可以查看所选范围的流水，还允许：'),
      h('div', { class: 'oauth-rows' }, permRows))
  );

  function syncTime() {
    monthField.hidden = timeSel.value !== 'month';
    yearField.hidden = timeSel.value !== 'year';
  }
  timeSel.addEventListener('change', syncTime);

  permBoxes.can_edit.addEventListener('change', () => {
    if (permBoxes.can_edit.checked) permBoxes.can_categorize.checked = true;
  });
  permBoxes.can_categorize.addEventListener('change', () => {
    if (!permBoxes.can_categorize.checked) permBoxes.can_edit.checked = false;
  });

  function applyMode(next) {
    customBox.hidden = next !== 'custom';
    if (next === 'daily') {
      bookSel.value = 'all';
      timeSel.value = 'all';
      permBoxes.can_create.checked = true;
      permBoxes.can_categorize.checked = true;
      permBoxes.can_edit.checked = true;
      permBoxes.can_delete.checked = false;
      permBoxes.can_read_notes.checked = true;
      hoursSel.value = '8760';
    } else if (next === 'readonly') {
      bookSel.value = '0';
      timeSel.value = 'month';
      monthInput.value = nowMonth;
      permBoxes.can_create.checked = false;
      permBoxes.can_categorize.checked = false;
      permBoxes.can_edit.checked = false;
      permBoxes.can_delete.checked = false;
      permBoxes.can_read_notes.checked = false;
      hoursSel.value = '720';
    }
    syncTime();
  }
  for (const [val, input] of Object.entries(radioInputs)) {
    input.addEventListener('change', () => { if (input.checked) applyMode(val); });
  }
  applyMode('daily');

  const errEl = h('p', { class: 'field-error', role: 'alert' });
  const approveBtn = h('button', { type: 'submit', class: 'btn primary' }, '同意授权');
  const cancelBtn = h('button', {
    type: 'button', class: 'btn',
    onclick: () => { location.replace(denyUrl()); }
  }, '拒绝');

  const form = h('form', { class: 'oauth-form', novalidate: true },
    modeGroup,
    customBox,
    h('p', { class: 'field-hint oauth-note' }, '可随时在记元「设置 → 智能体 / MCP 接入」撤销。'),
    h('div', { class: 'oauth-foot' }, errEl, h('div', { class: 'oauth-actions' }, cancelBtn, approveBtn))
  );

  form.addEventListener('submit', async e => {
    e.preventDefault();
    if (approveBtn.disabled) return;
    errEl.textContent = '';
    const all_books = bookSel.value === 'all';
    const book_id = all_books ? 0 : Number(bookSel.value);
    const period = timeSel.value === 'all' ? 'all' : timeSel.value === 'year' ? yearInput.value.trim() : monthInput.value.trim();
    if (timeSel.value === 'month' && !/^[1-9]\d{3}-(0[1-9]|1[0-2])$/.test(period)) {
      errEl.textContent = '请填写有效月份（YYYY-MM）。';
      return;
    }
    if (timeSel.value === 'year' && !/^[1-9]\d{3}$/.test(period)) {
      errEl.textContent = '请填写四位年份。';
      return;
    }
    setBusy(approveBtn, true, '正在授权');
    cancelBtn.disabled = true;
    try {
      const payload = {
        client_id: clientId,
        redirect_uri: redirectUri,
        code_challenge: codeChallenge,
        code_challenge_method: codeChallengeMethod,
        ...(state !== null && { state }),
        ...(resource && { resource }),
        book_id,
        all_books,
        month: period,
        can_create: permBoxes.can_create.checked,
        can_categorize: permBoxes.can_categorize.checked || permBoxes.can_edit.checked,
        can_edit: permBoxes.can_edit.checked,
        can_delete: permBoxes.can_delete.checked,
        can_read_notes: permBoxes.can_read_notes.checked,
        hours: Number(hoursSel.value)
      };
      const res = await fetch('/api/oauth/approve', {
        method: 'POST',
        credentials: 'same-origin',
        headers: {
          'Content-Type': 'application/json',
          'X-Money-Web': '1',
          'X-Money-User': String(user.id)
        },
        body: JSON.stringify(payload)
      });
      if (res.status === 401) {
        showLoginPrompt('登录状态已失效', '请重新登录记元后继续授权。');
        return;
      }
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.redirect_url) {
        throw new Error(data.detail || data.message || '授权失败，请重试');
      }
      location.replace(data.redirect_url);
    } catch (err) {
      errEl.textContent = err.message || '授权失败，请重试';
      setBusy(approveBtn, false);
      cancelBtn.disabled = false;
    }
  });

  root.replaceChildren(
    head([avatar(client.client_name, 'blue'), icon('link'), logo()], `「${client.client_name}」想连接你的记元`,
      h('p', { class: 'oauth-user' }, avatar(name), h('span', {}, `当前账号：${name}`))),
    form
  );
}

let checking = false;
async function init() {
  if (checking) return;
  checking = true;
  try {
    const modeRes = await fetch('/api/auth/mode', { cache: 'no-store' }).catch(() => null);
    const modeData = modeRes && modeRes.ok ? await modeRes.json().catch(() => null) : null;
    loginPath = modeData?.origo ? '/app/' : '/';

    const r = await fetch('/api/session', {
      credentials: 'same-origin',
      cache: 'no-store',
      headers: { 'X-Money-Web': '1' }
    });
    if (r.status === 401) {
      showLoginPrompt();
      return;
    }
    const s = await r.json().catch(() => null);
    if (!r.ok || !s?.user) throw new Error('无法读取登录状态');
    if (s.user.needs_setup) {
      showLoginPrompt('请先完成账号设置', '进入记元设置完成管理员账号开通后，回到本页继续授权。');
      return;
    }
    const authHeaders = { 'X-Money-Web': '1', 'X-Money-User': String(s.user.id) };
    const [ctxRes, booksRes] = await Promise.all([
      fetch(`/api/oauth/context?${new URLSearchParams({ client_id: clientId, redirect_uri: redirectUri })}`, {
        credentials: 'same-origin', cache: 'no-store', headers: authHeaders
      }),
      fetch('/api/books', {
        credentials: 'same-origin', cache: 'no-store', headers: authHeaders
      })
    ]);
    if (ctxRes.status === 401 || booksRes.status === 401) {
      showLoginPrompt();
      return;
    }
    const ctxData = await ctxRes.json().catch(() => ({}));
    if (!ctxRes.ok) throw new Error(ctxData.detail || ctxData.message || '客户端信息无效');
    const bookList = await booksRes.json().catch(() => null);
    if (!booksRes.ok || !Array.isArray(bookList)) throw new Error('账本列表读取失败，请重试');
    renderConsent(s.user, ctxData, bookList);
  } catch (err) {
    showError(err.message || '加载失败，请关闭后重新发起连接。');
  } finally {
    checking = false;
  }
}

window.addEventListener('focus', () => {
  if (waitingLogin) init();
});
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && waitingLogin) init();
});

init();
