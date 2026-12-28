import * as api from './api.js';
import { $, clearToast, h, replace, setBusy, toast, setChosenIcons } from './dom.js';
import * as m from './model.js';
import { openBooks, renderOverview, resetOverview } from './overview.js';
import { clearDay, renderLedger, resetLedger, setFilter, setupLedger } from './ledger.js';
import { discardEditor, editingId, isEditing, openEditor, setupEditor, syncEditor } from './editor.js';
import { isImporting, resetImporter, setupImporter } from './importer.js';
import { closeForms, closeSheet, showRecovery } from './forms.js';
import { clearGate, setupGate, showGate } from './gate.js';
import { loadAccount, resetAccount, setupAccount } from './account.js';
import { loadAdmin, resetAdmin, setupAdmin } from './admin.js';

const VIEWS = { overview: '总览', ledger: '明细', import: '导入', settings: '设置', admin: '成员管理' };
// 每次进入都从个人账本开始，选择不落盘。名字以 /books 为准，这里只是没读到时的默认名。
const PERSONAL = { id: 0, name: '个人账本', kind: 'personal' };
const state = { user: null, book: PERSONAL, books: [PERSONAL], entries: [], month: m.thisMonth(), editingId: null };
let stage = 'boot', view = 'overview', seenMonth = state.month;
let booksAt = 0; // 账本列表每次更新加一，更早发出的刷新不能带回旧名字
let request = 0, pending = null, newest = null, lastTry = 0, syncedAt = '';

const actions = {
  create: () => openEditor(),
  edit: entry => openEditor(entry),
  chooseBook,
  setMonth(month) { state.month = month; clearDay(); render(); },
  openDay(day) { setFilter({ day }); go('ledger'); },
  openCategory(category) { setFilter({ category }); go('ledger'); }
};

function setStage(next) {
  stage = next;
  document.body.dataset.stage = next;
}
function go(next) {
  if (location.hash === `#${next}`) route(); else location.hash = next;
}
function route() {
  if (stage !== 'app') return;
  const wanted = location.hash.slice(1);
  const next = wanted === 'admin' && !manages() ? 'settings' : Object.hasOwn(VIEWS, wanted) ? wanted : 'overview';
  const changed = next !== view;
  view = next;
  document.body.dataset.view = view;
  document.title = `${VIEWS[view]} · 记元`;
  $('#page-title').textContent = VIEWS[view];
  for (const name of Object.keys(VIEWS)) $(`#view-${name}`).hidden = name !== view;
  document.querySelectorAll('[data-nav]').forEach(a => a.dataset.nav === (view === 'admin' ? 'settings' : view) ? a.setAttribute('aria-current', 'page') : a.removeAttribute('aria-current'));
  if (changed) window.scrollTo(0, 0);
  $('#book-note').hidden = view !== 'ledger' && view !== 'import';
  drawUser(); drawBook();
  render();
  if (view === 'settings') loadAccount();
  if (view === 'admin') loadAdmin();
}
const manages = () => state.user?.role === 'owner' && !state.user.needs_setup;
function drawUser() {
  $('#rail-user').textContent = state.user?.display_name || '';
  $('#setup-tip').hidden = !state.user?.needs_setup || view === 'settings';
}
function setUser(user) { state.user = user; drawUser(); }
function drawBook() {
  document.querySelectorAll('[data-sales]').forEach(el => { el.hidden = !state.book.id; });
  document.querySelectorAll('[data-book]').forEach(n => { n.textContent = state.book.name; });
  const book = $('#rail-book');
  book.title = state.book.name;
  book.setAttribute('aria-label', `当前账本：${state.book.name}，切换账本`);
  $('#rail-company').hidden = state.book.kind !== 'company';
}
const personalName = () => state.books.find(b => b.id === 0)?.name || PERSONAL.name;
const lastMonth = () => state.entries.reduce((max, e) => m.monthOf(e) > max ? m.monthOf(e) : max, m.thisMonth());

function render() {
  if (stage !== 'app') return;
  state.editingId = editingId();
  $('#month-label').textContent = m.monthLabel(state.month);
  $('#month-next').disabled = state.month >= lastMonth();
  if (view === 'overview') renderOverview($('#view-overview'), state, actions);
  if (view === 'ledger') renderLedger(state, actions);
}

/* 数据 */
function refresh() {
  const id = ++request;
  lastTry = Date.now();
  $('#refresh').setAttribute('aria-busy', 'true');
  const work = (async () => {
    try {
      const { user } = await api.session();
      if (state.user && state.user.id !== user.id) { restart(); return await new Promise(() => {}); }
      api.bind(user.id);
      const at = booksAt;
      loadIcons();
      // 名字没读到不影响看账，沿用已有的名字。
      const [entries, books] = await Promise.all([api.load(), api.books(8000).catch(() => null)]);
      if (id !== request) return newest;
      accept(user, entries, at === booksAt ? books : null);
      return true;
    } catch (err) {
      if (id !== request) return newest;
      loadFailed(err);
      return false;
    } finally {
      if (id === request) { pending = null; $('#refresh').removeAttribute('aria-busy'); }
    }
  })();
  pending = newest = work;
  return work;
}

// 更新账本列表，返回当前账本的名字是否变了。只换名字，月份、筛选和草稿都不动。
function keepBooks(books) {
  booksAt++;
  state.books = books;
  const now = books.find(b => b.id === state.book.id);
  if (!now || now.name === state.book.name) return false;
  state.book = now; drawBook();
  return true;
}
// 自选图标单独加载，读不到或读得慢都不影响看账。换账本或刚改过图标时，更早发出的读取作废。
let iconsJob = 0;
function keepIcons(icons) {
  iconsJob++;
  if (setChosenIcons(icons)) render();
}
function loadIcons() {
  const mine = ++iconsJob;
  api.categories().then(icons => { if (mine === iconsJob) keepIcons(icons); }).catch(() => {});
}
function accept(user, entries, books) {
  const promoted = JSON.stringify(user) !== JSON.stringify(state.user);
  setUser(user);
  const changed = stage !== 'app' || JSON.stringify(entries) !== JSON.stringify(state.entries);
  const personal = personalName();
  const renamed = books ? keepBooks(books) : false;
  state.entries = entries;
  syncedAt = m.now().slice(11, 16);
  document.querySelectorAll('[data-synced]').forEach(n => { n.textContent = `${syncedAt} 已同步`; });
  $('#stale').hidden = true;
  const current = m.thisMonth();
  const rolled = current !== seenMonth;
  if (rolled && state.month === seenMonth) state.month = current;
  seenMonth = current;
  if (stage !== 'app') { clearGate(); setStage('app'); route(); }
  else {
    if (promoted && (view === 'settings' || view === 'admin')) route();
    else if (view === 'settings' && (renamed || personal !== personalName())) loadAccount();
    if (changed || rolled) { render(); syncEditor(); }
    else if (renamed) render();
  }
}

/* 账本 */
// 编辑、核对账单和提交期间不换账本，草稿和预览都只属于打开时的账本。
const bookLock = () => isEditing() ? '请先保存或关闭正在填写的流水，再换账本。'
  : isImporting() ? '导入还没有完成，请先导入或取消，再换账本。' : '';
function chooseBook() {
  if (stage !== 'app') return;
  const lock = bookLock();
  if (lock) return toast(lock);
  openBooks({
    current: () => state.book, books: () => state.books, load: api.books, create: api.createBook, rename: api.renameBook, enter: enterBook,
    keep(books) {
      const personal = personalName(), renamed = keepBooks(books);
      if (renamed) render();
      if (view === 'settings' && (renamed || personal !== personalName())) loadAccount();
    }
  });
}
// 先取到目标账本的流水，再一起换上账本和内容。失败时原账本原样保留。
async function enterBook(book, alive) {
  const entries = await api.load(book.id);
  if (!alive() || stage !== 'app') return;
  const lock = bookLock();
  if (lock) throw new Error(lock);
  // 旧账本还没回来的刷新全部作废，等它的调用者直接得到已完成。
  request++; pending = null; newest = Promise.resolve(true); lastTry = Date.now();
  $('#refresh').removeAttribute('aria-busy');
  api.useBook(book.id);
  seenMonth = m.thisMonth();
  Object.assign(state, { book: state.books.find(b => b.id === book.id) || book, entries: [], month: seenMonth });
  resetOverview(); resetLedger(); resetImporter(); drawBook();
  keepIcons([]); loadIcons();
  accept(state.user, entries);
  render();
  $('#export-error').textContent = '';
  if (view === 'settings') loadAccount(); // 授权列表和说明跟着账本走
  closeSheet();
  // 电脑在侧栏切换，手机在总览切换，焦点还给看得见的那个。
  [...document.querySelectorAll('.book-switch')].find(b => b.offsetParent)?.focus({ preventScroll: true });
  toast(`已切换到${state.book.name}`);
}

function loadFailed(err) {
  const message = err.message || '请检查网络后重试。';
  if (stage === 'app') {
    $('#stale-text').textContent = `没有刷新成功，正在显示 ${syncedAt} 的内容。${message}`;
    $('#stale').hidden = false;
  } else {
    clearGate(); setStage('boot');
    $('#boot-message').textContent = message;
    $('#boot-loading').hidden = true;
    $('#boot-error').hidden = false;
  }
}

function boot() {
  $('#boot-loading').hidden = false;
  $('#boot-error').hidden = true;
  return refresh();
}

/* 会话 */
// 离开一个账号时清掉它的全部内容。旧请求由 api.drop 作废，不会再回填。
function wipe() {
  api.drop();
  request++; pending = newest = null; syncedAt = ''; seenMonth = m.thisMonth();
  keepIcons([]);
  Object.assign(state, { user: null, book: PERSONAL, books: [PERSONAL], entries: [], month: seenMonth, editingId: null });
  setStage('boot');
  discardEditor(); closeForms(); clearGate(); clearToast();
  if ($('#months').open) $('#months').close();
  replace($('#months-grid')); replace($('#view-overview'));
  resetOverview(); resetLedger(); resetImporter(); resetAccount(); resetAdmin(); drawUser(); drawBook();
  $('#refresh').removeAttribute('aria-busy');
  $('#stale').hidden = true; $('#stale-text').textContent = '';
  document.querySelectorAll('[data-synced]').forEach(n => { n.textContent = ''; });
  document.title = '记元';
}
function showLogin(options) {
  wipe();
  setStage('login');
  showGate(options);
}
// 登录失效可能只是另一个标签页换了账号，先清空，再问服务器现在是谁。
let expiredHint = '';
function restart(hint = '') {
  wipe();
  expiredHint = hint;
  boot();
}
api.listen({
  changed: () => restart(),
  expired() {
    if (stage === 'app') return restart('登录已失效，请重新登录。未保存的内容已清除。');
    const hint = expiredHint;
    expiredHint = '';
    showLogin({ hint });
  }
});
setupGate(async result => {
  if (result.recovery_code) await showRecovery(result.recovery_code);
  await refresh();
});

function home() { history.replaceState(null, '', '#overview'); view = 'overview'; }
async function signOut(id, button) {
  setBusy(button, true, '正在退出');
  let failed = false;
  // 401 表示这个会话已经失效，本机照常清空，不影响其他标签页的账号。
  try { await api.logout(id); } catch (err) { failed = err.status !== 401; }
  setBusy(button, false);
  home();
  showLogin(failed
    ? { hint: '本页内容已清空，但服务器没有确认退出，登录可能仍有效。请联网后重试。', retry: e => signOut(id, e.currentTarget) }
    : { hint: '已退出登录。' });
}
$('#logout').addEventListener('click', e => signOut(state.user.id, e.currentTarget));

/* 月份选择 */
let pickYear = 0;
function drawMonths() {
  const groups = m.groupBy(state.entries, m.monthOf), last = lastMonth();
  $('#months-year').textContent = `${pickYear}年`;
  $('#year-next').disabled = pickYear >= Number(last.slice(0, 4));
  replace($('#months-grid'), Array.from({ length: 12 }, (_, i) => {
    const month = `${pickYear}-${String(i + 1).padStart(2, '0')}`, list = groups.get(month);
    return h('button', { type: 'button', disabled: month > last, 'aria-current': month === state.month ? 'true' : null, onclick: () => { $('#months').close(); actions.setMonth(month); } },
      h('span', {}, `${i + 1}月`), h('small', { class: 'num' }, list ? `支出 ${m.shortMoney(m.summarize(list).net)}` : '无流水'));
  }));
}
$('#month-open').addEventListener('click', () => { pickYear = Number(state.month.slice(0, 4)); drawMonths(); $('#months').showModal(); $('#months-grid [aria-current]')?.focus(); });
$('#year-prev').addEventListener('click', () => { pickYear--; drawMonths(); });
$('#year-next').addEventListener('click', () => { pickYear++; drawMonths(); });
$('#months-now').addEventListener('click', () => { $('#months').close(); actions.setMonth(m.thisMonth()); });
$('#months-close').addEventListener('click', () => $('#months').close());
$('#months').addEventListener('click', e => { if (e.target === e.currentTarget) e.currentTarget.close(); });
$('#month-prev').addEventListener('click', () => actions.setMonth(m.shiftMonth(state.month, -1)));
$('#month-next').addEventListener('click', () => actions.setMonth(m.shiftMonth(state.month, 1)));

/* 全局动作 */
$('#rail-book').addEventListener('click', chooseBook);
document.querySelectorAll('[data-action="new"]').forEach(b => b.addEventListener('click', actions.create));
async function manualRefresh() { if (await refresh()) toast('已是最新'); }
document.querySelectorAll('[data-action="refresh"], #refresh, #stale-retry').forEach(b => b.addEventListener('click', manualRefresh));
$('#boot-retry').addEventListener('click', boot);
$('#skip').addEventListener('click', e => { e.preventDefault(); $('#content').focus(); });
document.querySelectorAll('[name="theme"]').forEach(r => {
  r.checked = r.value === window.moneyTheme.get();
  r.addEventListener('change', () => window.moneyTheme.set(r.value));
});
document.addEventListener('keydown', e => {
  if (stage !== 'app' || e.ctrlKey || e.metaKey || e.altKey || e.isComposing || document.querySelector('dialog:modal')) return;
  if (e.target.closest('input, textarea, select, dialog')) return;
  if (e.key === 'n') { e.preventDefault(); actions.create(); }
  if (e.key === '/') { e.preventDefault(); go('ledger'); requestAnimationFrame(() => $('#search').focus()); }
});
// 文件拖偏了也不要让浏览器离开当前页面。
for (const type of ['dragover', 'drop']) window.addEventListener(type, e => e.preventDefault());

// 回到前台、切回窗口、网络恢复时静默刷新。几个事件常同时触发，3 秒内只取一次。
function wake() {
  if (document.visibilityState !== 'visible' || stage !== 'app' || pending || Date.now() - lastTry < 3000) return;
  refresh();
}
document.addEventListener('visibilitychange', wake);
window.addEventListener('focus', wake);
window.addEventListener('pageshow', wake);
window.addEventListener('online', wake);
window.addEventListener('hashchange', route);

setupLedger(render);
setupImporter({ refresh, openMonth(month) { state.month = month; setFilter(); go('ledger'); } });
setupEditor({
  entries: () => state.entries, refresh, changed: render, icons(list, book) { if (book === state.book.id) keepIcons(list); },
  async saved(entry, isNew) {
    if (isNew) state.month = m.monthOf(entry);
    const ok = await refresh();
    render();
    toast(ok ? (isNew ? `已记入${m.monthLabel(m.monthOf(entry))}` : '已保存') : '已保存，列表暂未刷新');
  }
});
setupAccount({ user: () => state.user, book: () => state.book, personal: personalName, setUser, refresh, deleted() {
  const hint = state.user?.origo ? '记元数据已清除，元知账号不受影响。' : '账号已注销，流水已删除。';
  home(); showLogin({ hint });
} });
setupAdmin({ user: () => state.user });
document.body.dataset.view = view;
boot();
