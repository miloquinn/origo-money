import { $, h, icon, tile, avatar, setBusy } from './dom.js';
import { grantPicker } from './grant.js';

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
  const personal = bookList.find(b => b.id === 0) || { id: 0, name: '个人账本' };
  const picker = grantPicker({ books: bookList.map(b => [b.id, b.name]), readonlyBook: personal, initial: 'daily' });

  const errEl = h('p', { class: 'field-error', role: 'alert' });
  const approveBtn = h('button', { type: 'submit', class: 'btn primary' }, '同意授权');
  const cancelBtn = h('button', {
    type: 'button', class: 'btn',
    onclick: () => { location.replace(denyUrl()); }
  }, '拒绝');

  const form = h('form', { class: 'oauth-form', novalidate: true },
    picker.node,
    h('p', { class: 'field-hint oauth-note' }, '可随时在记元「设置 → 智能体 / MCP 接入」撤销。'),
    h('div', { class: 'oauth-foot' }, errEl, h('div', { class: 'oauth-actions' }, cancelBtn, approveBtn))
  );

  form.addEventListener('submit', async e => {
    e.preventDefault();
    if (approveBtn.disabled) return;
    errEl.textContent = '';
    const invalid = picker.check();
    if (invalid) { errEl.textContent = invalid; picker.input.focus(); return; }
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
        ...picker.read()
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
