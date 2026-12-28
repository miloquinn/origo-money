import * as api from './api.js';
import { categoryGroup, categoryIcons } from './categories.js';
import { $, categoryIcon, chosenCategories, chosenIcon, h, icon, setBusy, toast } from './dom.js';
import { closeSheet, showSheet } from './forms.js';
import * as m from './model.js';

const PRESETS = {
  expense: ['餐饮', '交通', '购物', '居家', '医疗', '娱乐'], refund: ['购物', '餐饮', '交通'],
  sales_return: ['销售退款'], income: ['工资', '其他收入'], transfer: ['转账']
};
const LABELS = { kind: '类型', cents: '金额', merchant: '商家或对象', category: '分类', time: '时间', note: '备注' };
const FIELDS = Object.keys(LABELS);
const dockable = window.matchMedia('(min-width: 1200px)');

let ctx, dialog, form, picker;
let active = false;      // 有一份正在编辑的草稿
let original = null;     // 编辑所基于的版本，新建为 null
let requestId;
let book = 0;            // 打开时所在的账本，保存和删除只发往这里
let snapshot = '';
let busy = false, conflict = false, moving = false, categoryTouched = false;
let opener = null;
let swapping = false;    // 分类面板处于换图标状态
let shaping = null;        // 正在新建或换图标的分类：{ name, icon }，name 为空表示新建

export const editingId = () => (active && original ? original.id : null);
export const isEditing = () => active;

// ctx: entries() / refresh() / saved(entry, isNew) / changed()
export function setupEditor(context) {
  ctx = context; dialog = $('#editor'); form = $('#editor-form'); picker = $('#categories');
  form.addEventListener('submit', e => { e.preventDefault(); submit(); });
  form.addEventListener('input', e => {
    if (e.target.getAttribute('aria-invalid')) setError(e.target.name, '');
    if (e.target.name === 'note' || e.target.name === 'kind') review();
  });
  // 只改草稿，点保存才写入账本。
  $('#received-now').addEventListener('click', () => {
    if (!m.isDue(original)) return;
    form.elements.kind.value='income';
    form.elements.time.value=m.now().slice(0,16);
    form.elements.note.value=form.elements.note.value.replace(/^【待收款】/,'').replace(/等待买家收货后打款|待确认收款/,'已收款');
    review();
  });
  $('#review-done').addEventListener('click', () => {
    form.elements.note.value = m.dropPending(form.elements.note.value);
    review();
    $('#editor-save').focus();
  });
  form.elements.merchant.addEventListener('change', suggestCategory);
  form.elements.category.addEventListener('click', openCategories);
  $('#categories-query').addEventListener('input', drawCategories);
  $('#categories-form').addEventListener('submit', e => {
    e.preventDefault();
    const { exact, text } = categoryChoice();
    if (exact) chooseCategory(exact); else if (text) openCategoryForm();
  });
  $('#categories-edit').addEventListener('click', () => { swapping = !swapping; drawCategories(); });
  $('#categories-close').addEventListener('click', () => picker.close());
  picker.addEventListener('click', e => { if (e.target === picker) picker.close(); });
  picker.addEventListener('cancel', e => { if (shaping) { e.preventDefault(); closeCategoryForm(); } });
  picker.addEventListener('close', () => { shaping = null; });
  $('#category-form').addEventListener('submit', e => { e.preventDefault(); saveCategory(); });
  $('#category-back').addEventListener('click', closeCategoryForm);
  $('#category-reset').addEventListener('click', () => saveCategory(true));
  $('#category-new').addEventListener('input', () => { $('#category-error').textContent = ''; drawCategoryForm(); });
  $('#editor-cancel').addEventListener('click', requestClose);
  $('#discard-yes').addEventListener('click', close);
  $('#discard-no').addEventListener('click', () => { $('#editor-discard').hidden = true; });
  $('#delete-ask').addEventListener('click', () => { deleteStep(true); $('#delete-no').focus(); });
  $('#delete-no').addEventListener('click', () => { deleteStep(false); $('#delete-ask').focus(); });
  $('#delete-yes').addEventListener('click', removeEntry);
  dialog.addEventListener('cancel', e => { e.preventDefault(); requestClose(); });
  dialog.addEventListener('close', () => { if (active && !moving && !dialog.open) { if (busy) show(); else close(); } });
  dialog.addEventListener('keydown', e => {
    if (e.key === 'Escape' && !e.isComposing && !dialog.matches(':modal')) { e.preventDefault(); requestClose(); }
  });
  dockable.addEventListener('change', () => { if (dialog.open) { picker.close(); closeSheet(); moving = true; dialog.close(); moving = false; show(); } });
}

function show() {
  if (dialog.open) return;
  const docked = dockable.matches;
  document.body.classList.toggle('docked', docked);
  docked ? dialog.show() : dialog.showModal();
}

export function openEditor(entry = null) {
  if (busy) return;
  if (active && dirty()) { show(); requestClose(); return; }
  if (!active) opener = document.activeElement;
  active = true;
  requestId = api.randomId();
  book = api.currentBook();
  fill(entry);
  show();
  $('.editor-body').scrollTop = 0;
  // 手机编辑旧流水时不主动弹键盘，新建直接进入金额。
  (entry && !dockable.matches ? $('#editor-cancel') : form.elements.amount).focus();
  ctx.changed();
}

function fill(entry) {
  original = entry ? { ...entry } : null;
  conflict = false;
  const f = form.elements;
  f.kind.value = entry?.kind || 'expense';
  f.amount.value = entry ? m.amountInput(entry.cents) : '';
  f.merchant.value = entry?.merchant || '';
  setCategory(entry?.category || '');
  f.time.value = (entry?.time || m.now()).slice(0, 16);
  f.note.value = entry?.note || '';
  categoryTouched = Boolean(entry);
  snapshot = raw();
  $('#editor-title').textContent = entry ? '编辑流水' : '记一笔';
  $('#editor-extra').hidden = !entry;
  showSource(entry);
  for (const name of ['amount', 'merchant', 'category', 'time']) setError(name, '');
  $('#editor-discard').hidden = true;
  deleteStep(false); showConflict(null); fail(''); review(); lock(false);
}

function showSource(entry) { $('#editor-source').textContent = entry ? `来源：${m.originOf(entry)}` : ''; }

function review() {
  $('#received-now').hidden = !m.isDue(original) || form.elements.kind.value!=='transfer';
  const pending = m.isPending(form.elements.note.value);
  $('#review-done').hidden = !original || !pending;
  $('#review-hint').textContent = m.isPending(original?.note) && !pending ? '保存后标为已核对。' : '';
}

const raw = () => JSON.stringify(['kind', 'amount', 'merchant', 'category', 'time', 'note'].map(n => form.elements[n].value));
const dirty = () => raw() !== snapshot;
const latest = () => original && ctx.entries().find(e => e.id === original.id);
const same = (a, b) => FIELDS.every(k => (a[k] || '') === (b[k] || ''));

function setCategory(name) {
  form.elements.category.value = name;
  $('#category-name').textContent = name || '请选择';
  $('#category-icon').replaceChildren(...(name ? [categoryIcon(name)] : []));
}

// 可选分类：常用的在前，正在用的一定列出。
function categories() {
  const kind = form.elements.kind.value, current = form.elements.category.value;
  const counts = new Map();
  for (const e of ctx.entries()) if (e.kind === kind) counts.set(e.category, (counts.get(e.category) || 0) + 1);
  const presets = book && kind === 'income' ? ['主营业务收入','其他收入'] : book && kind === 'expense' ? ['服务器与算力','管理费用','财务费用'] : PRESETS[kind];
  return [...new Set([...[...counts].sort((a, b) => b[1] - a[1]).map(x => x[0]), ...presets, ...unusedCategories(), current])].filter(Boolean);
}

// 新建后还没记过账的分类，三种类型里都能选到。
function unusedCategories() {
  const used = new Set(ctx.entries().map(e => e.category));
  return chosenCategories().filter(name => !used.has(name));
}

function categoryChoice() {
  const text = $('#categories-query').value.trim(), key = text.toLowerCase(), names = categories();
  return { text, matches: names.filter(name => name.toLowerCase().includes(key)), exact: names.find(name => name.toLowerCase() === key) };
}

function pickCategory(name) {
  setCategory(name); categoryTouched = true; setError('category', '');
  picker.close();
}
const chooseCategory = name => swapping ? openCategoryForm(name) : pickCategory(name);

function drawCategories() {
  const { matches } = categoryChoice(), current = form.elements.category.value;
  $('#categories-edit').setAttribute('aria-pressed', String(swapping));
  $('#categories-hint').hidden = !swapping;
  $('#categories-list').replaceChildren(
    ...matches.map(name => h('li', {}, h('button', { type: 'button', title: name, 'aria-current': name === current && 'true', onclick: () => chooseCategory(name) },
      categoryIcon(name), h('span', {}, name)))),
    ...(swapping ? [] : [h('li', {}, h('button', { type: 'button', onclick: () => openCategoryForm() }, h('span', { class: 'cat-icon new' }, icon('plus')), h('span', {}, '新建')))]));
}

function openCategories() {
  $('#categories-query').value = ''; swapping = false; shaping = null;
  $('#categories-browse').hidden = false; $('#category-form').hidden = true;
  drawCategories();
  picker.showModal();
  // 当前分类排在后面时，打开就能看到勾选。
  $('#categories-list').scrollTop = 0;
  $('#categories-list [aria-current]')?.scrollIntoView({ block: 'nearest' });
  // 触屏不主动弹键盘，先看列表。
  (window.matchMedia('(hover: hover)').matches ? $('#categories-query') : $('#categories-close')).focus();
}

function openCategoryForm(name = '') {
  const chosen = chosenIcon(name);
  shaping = { name, icon: categoryIcons.some(x => x.key === chosen) ? chosen : '', busy: false };
  const field = $('#category-new');
  field.value = name || $('#categories-query').value.trim(); field.readOnly = Boolean(name);
  $('#category-title').textContent = name ? '换图标' : '新建分类';
  $('#category-error').textContent = '';
  const reset = $('#category-reset');
  // 上次保存途中登录失效时，按钮还停在忙碌状态。
  setBusy(reset, false); setBusy($('#category-save'), false);
  reset.hidden = !name || chosen === undefined;
  reset.textContent = unusedCategories().includes(name) ? '删除这个分类' : '恢复默认图标';
  $('#categories-browse').hidden = true; $('#category-form').hidden = false;
  drawCategoryForm();
  $('#category-icons').scrollTop = 0;
  if (name) $('#category-icons [aria-pressed="true"]')?.focus(); else field.focus();
}
function closeCategoryForm() {
  if (shaping?.busy) return;
  shaping = null;
  $('#category-form').hidden = true; $('#categories-browse').hidden = false;
  drawCategories();
  $('#categories-close').focus();
}
// 没选图标时按名称自动配，选中的再点一次就取消。
function drawCategoryForm() {
  const name = $('#category-new').value.trim(), on = shaping.icon || categoryGroup(name).key, list = $('#category-icons');
  $('#category-preview').replaceChildren(name || on ? categoryIcon(name, on) : h('span', { class: 'cat-icon new' }, icon('plus')));
  const focused = list.contains(document.activeElement) && document.activeElement.dataset.key;
  list.replaceChildren(...categoryIcons.map(({ key, label }) => h('li', {}, h('button', {
    type: 'button', data: { key }, title: label, 'aria-label': label, 'aria-pressed': String(key === on),
    onclick: () => { shaping.icon = shaping.icon === key ? '' : key; drawCategoryForm(); } }, categoryIcon('', key)))));
  if (focused) list.querySelector(`[data-key="${focused}"]`)?.focus({ preventScroll: true });
}

async function saveCategory(reset = false) {
  if (!shaping || shaping.busy) return;
  const mine = shaping, fresh = !mine.name, name = mine.name || $('#category-new').value.trim(), error = $('#category-error');
  error.textContent = !name ? '请填写分类名称。' : [...name].length > 32 ? '分类最多 32 个字。'
    : fresh && categories().some(x => x.toLowerCase() === name.toLowerCase()) ? '已有同名分类。' : '';
  if (error.textContent) return $('#category-new').focus();
  mine.busy = true;
  const button = $(reset ? '#category-reset' : '#category-save');
  setBusy(button, true, reset ? '正在处理' : '正在保存');
  let failure = null;
  // auto 表示保留这个分类，图标仍按名称自动配。
  const at = book;
  try { ctx.icons(await api.saveCategory(name, reset ? '' : mine.icon || 'auto', at), at); }
  catch (err) { failure = err; }
  setBusy(button, false); mine.busy = false;
  if (shaping !== mine) return;
  // 旧版服务端不能存图标，分类名仍可照常使用。
  const old = [404, 405].includes(failure?.status);
  if (failure && !(old && fresh)) { error.textContent = old ? '当前服务器版本较旧，还不能换图标。' : failure.message; return; }
  if (form.elements.category.value) setCategory(form.elements.category.value);
  if (fresh) { pickCategory(name); if (old) toast('当前服务器版本较旧，图标没有保存。'); }
  else closeCategoryForm();
}

// 同一商家沿用最近一次的分类，已手动填过就不动。
function suggestCategory() {
  const name = form.elements.merchant.value.trim(), kind = form.elements.kind.value;
  if (!name || categoryTouched) return;
  const hit = ctx.entries().filter(e => e.merchant === name && e.kind === kind).sort(m.newestFirst)[0];
  if (hit) { setCategory(hit.category); setError('category', ''); }
}

function setError(name, message) {
  const input = form.elements[name], node = $(`#e-${name}`);
  if (!node) return;
  node.textContent = message;
  message ? input.setAttribute('aria-invalid', 'true') : input.removeAttribute('aria-invalid');
}
function fail(message) {
  const node = $('#editor-error');
  node.textContent = message; node.hidden = !message;
  if (message) node.scrollIntoView({ block: 'nearest' });
}

function read() {
  const f = form.elements;
  const cents = m.parseAmount(f.amount.value);
  const merchant = f.merchant.value.trim(), category = f.category.value.trim(), time = f.time.value;
  const validTime = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(time);
  setError('amount', cents ? '' : f.amount.value.trim() ? '金额需大于 0，最多两位小数。' : '请填写金额。');
  setError('merchant', merchant ? '' : '请填写商家或对象。');
  setError('category', category ? '' : '请选择或填写分类。');
  setError('time', validTime ? '' : '请选择完整的日期和时间。');
  const bad = form.querySelector('[aria-invalid="true"]');
  if (bad) { bad.focus(); return null; }
  return draft();
}
function draft() {
  const f = form.elements, time = f.time.value;
  // 控件只到分钟，时间没改就保留原来的秒。
  const full = original && original.time.slice(0, 16) === time.slice(0, 16) ? original.time : `${time.slice(0, 16)}:00`;
  return { time: full, kind: f.kind.value, cents: m.parseAmount(f.amount.value), merchant: f.merchant.value.trim(), category: f.category.value.trim(), note: f.kind.value==='transfer'? f.note.value.trim(): f.note.value.trim().replace(/^【待收款】/,'') };
}

function lock(on, label) {
  busy = on;
  setBusy($('#editor-save'), on, label || '保存中');
  $('#editor-save').disabled = on || conflict;
  $('.editor-body').inert = on;
  $('#editor-cancel').disabled = on;
}

// confirmed 是服务端对这份草稿给出的重复确认串，只由对比弹窗传入，用一次即弃。
async function submit(force = false, confirmed = '') {
  if (busy || conflict || !active) return;
  const data = read();
  if (!data) return;
  if (original && !dirty() && !force) return close();
  const known = new Set(ctx.entries().map(e => e.id));
  const isNew = !original;
  fail(''); lock(true);
  try {
    await api.save(original ? { ...original, ...data } : data, requestId, book, confirmed);
  } catch (failure) {
    let err = failure;
    if (isNew && api.duplicateOf(err)) return askDuplicate(err, data);
    // 保存失败时核对服务器现状：可能已写入但响应丢失，也可能被别处改过。
    const fresh = await ctx.refresh();
    if (!active) return;
    const rejected = err.status >= 400 && err.status < 500;
    const now = latest();
    let landed = false;
    if (isNew && fresh && !rejected && ctx.entries().some(e => !known.has(e.id) && same(e, data))) {
      // 内容相同的也可能是另一台设备记的。用同一个 request_id 再问一次：已写入会拿回原记录，没写入则正常保存或提示重复。
      try { await api.save(data, requestId, book, confirmed); landed = true; }
      catch (again) {
        if (!active) return;
        if (api.duplicateOf(again)) return askDuplicate(again, data);
        err = again;
      }
    } else if (!isNew) landed = Boolean(fresh && now && now.version !== original.version && same(now, data));
    if (!landed) {
      lock(false);
      if (fresh && original && (!now || now.version !== original.version)) showConflict(now || 'deleted');
      else fail(err.message || '保存失败，请重试。');
      return;
    }
  }
  lock(false);
  close();
  await ctx.saved(data, isNew);
}

// 同一分钟同额：先对比再决定。确认只对弹窗里这份内容有效，返回编辑后重新保存会重新核对。
function askDuplicate(err, data) {
  const { entry, confirmation } = api.duplicateOf(err), draftId = requestId, shown = raw();
  lock(false);
  const line = (label, a, b) => h('tr', {}, h('th', { scope: 'row' }, label), h('td', {}, a), h('td', {}, b));
  const back = h('button', { type: 'button', class: 'btn', onclick: closeSheet }, '返回编辑');
  const both = h('button', { type: 'button', class: 'btn primary', onclick: () => {
    if (both.disabled) return;
    both.disabled = true;
    closeSheet();
    if (active && requestId === draftId) submit(false, raw() === shown ? confirmation : '');
  } }, '两笔都记');
  showSheet(h('div', { class: 'duplicate' },
    h('h2', { id: 'sheet-title' }, '可能重复记账'),
    h('p', { class: 'muted' }, `一分钟内已有一笔同额${m.KINDS[entry.kind] || '流水'}，本笔还没有保存。`),
    h('table', {},
      h('thead', {}, h('tr', {}, h('td'), h('th', { scope: 'col' }, '已有'), h('th', { scope: 'col' }, '本笔'))),
      h('tbody', {},
        line('金额', m.signedMoney(entry), m.signedMoney(data)),
        line('商户', entry.merchant || '无', data.merchant),
        line('时间', display('time', entry.time), display('time', data.time)),
        line('设备', m.deviceOf(entry), '本机'))),
    h('div', { class: 'form-actions' }, back, both)));
  back.focus();
}

function deleteStep(asking) { $('#delete-ask').hidden = asking; $('#delete-confirm').hidden = !asking; }

async function removeEntry() {
  if (busy || !original) return;
  fail(''); lock(true, '删除中');
  try {
    await api.remove(original, book);
  } catch (err) {
    const fresh = await ctx.refresh();
    if (!active) return;
    const now = latest();
    if (!fresh || now) {
      lock(false); deleteStep(false);
      if (fresh && now.version !== original.version) showConflict(now);
      else fail(err.message || '删除失败，请重试。');
      return;
    }
  }
  lock(false);
  close();
  const ok = await ctx.refresh();
  toast(ok ? '已删除' : '已删除，列表暂未刷新');
}

const display = (key, value) => key === 'cents' ? (value ? m.money(value) : '未填写') : key === 'kind' ? m.KINDS[value]
  : key === 'time' ? value.replace('T', ' ').slice(0, 16) : value || '无';

function showConflict(now) {
  const box = $('#editor-conflict');
  conflict = Boolean(now);
  box.hidden = !conflict;
  $('#editor-save').disabled = busy || conflict;
  $('#delete-ask').disabled = conflict;
  if (!conflict) return box.replaceChildren();
  deleteStep(false); fail(''); $('#editor-discard').hidden = true;
  const button = (text, onclick, primary) => h('button', { type: 'button', class: `btn${primary ? ' primary' : ''}`, onclick }, text);
  if (now === 'deleted') {
    box.replaceChildren(h('h3', {}, '这笔流水已在别处删除'), h('p', {}, '你填写的内容还在，可以另存为一笔新流水。'),
      h('div', { class: 'import-actions' }, button('另存为新流水', () => {
        original = null; showConflict(null);
        $('#editor-title').textContent = '记一笔'; $('#editor-extra').hidden = true;
        submit();
      }, true), button('不保留', close)));
  } else {
    const mine = draft();
    const diff = FIELDS.filter(k => (mine[k] || '') !== (now[k] || ''));
    box.replaceChildren(h('h3', {}, '这笔流水已在别处修改'),
      h('p', {}, diff.length ? '先核对不同之处，再决定保留哪一份。' : '最新内容与你填写的一致。'),
      diff.length && h('dl', {}, diff.map(k => h('div', {}, h('dt', {}, LABELS[k]), h('dd', {}, `最新：${display(k, now[k])}`), h('dd', {}, `你填的：${display(k, mine[k])}`)))) || '',
      h('div', { class: 'import-actions' }, button('使用最新内容', () => { fill(now); ctx.changed(); }, true),
        diff.length ? button('用我填的覆盖', () => { original = { ...now }; showConflict(null); submit(true); }) : ''));
  }
  $('.editor-body').scrollTop = 0;
}

// 后台刷新后核对正在编辑的这笔：没动过就跟上最新，动过就提示冲突。
export function syncEditor() {
  if (!active || busy) return;
  if (!original) return;
  const now = latest();
  if (!now) return showConflict('deleted');
  showSource(now);
  if (now.version === original.version) return conflict ? showConflict(null) : undefined;
  if (!dirty()) return fill(now);
  showConflict(now);
}

function requestClose() {
  if (busy) return;
  if (dirty() && $('#editor-discard').hidden) {
    $('#editor-discard').hidden = false;
    $('.editor-body').scrollTop = 0;
    $('#discard-no').focus();
  } else if (!dirty()) close();
}

function close() {
  active = false; original = null; conflict = false;
  picker.close();
  if (dialog.open) dialog.close();
  document.body.classList.remove('docked');
  form.reset(); setCategory('');
  $('#editor-conflict').replaceChildren(); $('#categories-list').replaceChildren(); $('#categories-query').value = '';
  ctx.changed();
  if (opener?.isConnected) opener.focus({ preventScroll: true });
  opener = null;
}

// 退出、过期或换号：草稿属于上一个账号，立即清空。
export function discardEditor() {
  if (!active) return;
  opener = null;
  fill(null);
  close();
}
