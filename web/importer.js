import * as api from './api.js';
import { $, categoryIcon, h, icon, replace, setBusy } from './dom.js';
import * as m from './model.js';

let ctx, file = null, job = 0, committing = false;
let working = false;     // 正在核对、等待确认或提交，期间不能换账本
let book = 0;            // 核对时所在的账本，提交只发往这里
export const isImporting = () => working;

// ctx: refresh() / openMonth(month)
export function setupImporter(context) {
  ctx = context;
  const input = $('#import-file'), drop = $('#drop');
  input.addEventListener('change', () => { const picked = input.files[0]; input.value = ''; if (picked) preview(picked); });
  drop.addEventListener('dragover', e => { e.preventDefault(); drop.classList.add('over'); });
  drop.addEventListener('dragleave', () => drop.classList.remove('over'));
  drop.addEventListener('drop', e => {
    e.preventDefault(); drop.classList.remove('over');
    if (e.dataTransfer.files[0]) preview(e.dataTransfer.files[0]);
  });
}

export function resetImporter() { job++; file = null; committing = false; working = false; pickable(true); replace($('#import-result')); }
function pickable(on) { $('#import-pick').hidden = !on; }

function card(...children) { replace($('#import-result'), h('div', { class: 'panel import-card' }, ...children)); }
const again = text => h('button', { type: 'button', class: 'btn', onclick: () => { resetImporter(); $('#import-file').focus(); } }, text);

function problem(title, message, retry) {
  working = false;
  card(h('h2', {}, title), file && h('p', { class: 'import-file-name' }, file.name), h('p', { class: 'notice error', role: 'alert' }, message),
    h('div', { class: 'import-actions' }, retry, again('换一个文件')));
}

async function preview(picked) {
  if (committing) return;
  const mine = ++job;
  file = picked;
  book = api.currentBook(); working = true;
  pickable(false);
  if (!/\.(csv|xlsx)$/i.test(file.name)) return problem('不能读取这个文件', '请选择 CSV 或 XLSX 格式的账单。');
  card(h('h2', {}, '正在核对账单'), h('p', { class: 'import-file-name' }, file.name), h('span', { class: 'boot-line' }));
  try {
    const result = await api.importFile(file, false, undefined, [], book);
    if (mine === job) showPreview(result);
  } catch (err) {
    if (mine !== job) return;
    problem('账单没有读出来', err.message || '请检查文件后重试。', h('button', { type: 'button', class: 'btn primary', onclick: () => preview(picked) }, '重试'));
  }
}

const warnings = list => list?.length ? h('div', { class: 'warnings' }, h('strong', {}, `${list.length} 条提醒，不影响导入`), h('ul', {}, list.map(w => h('li', {}, w)))) : null;

function showPreview({ added, skipped, warnings: notes, rows, similar=[], revision }) {
  const selected = new Set();
  const confirm = h('button', { type: 'button', class: 'btn primary' });
  const cancel = again(added || similar.length ? '取消' : '换一个文件');
  const heading = h('h2');
  const summary = h('p', { 'aria-live': 'polite' });
  const error = h('p', { class: 'notice error', role: 'alert', hidden: true });
  const update = () => {
    const count = added + selected.size;
    heading.textContent = count ? `将新增 ${count} 笔流水` : similar.length ? '请核对相似流水' : '没有需要新增的流水';
    summary.textContent = skipped > selected.size ? `跳过 ${skipped - selected.size} 笔。` : '没有跳过的记录。';
    confirm.textContent = `导入 ${count} 笔`;
    confirm.disabled = !count;
  };
  const list = similar.length ? h('fieldset', { class:'review-pairs' },
    h('legend', {}, `${similar.length} 笔金额相同、时间相近`),
    h('p', { class:'muted' }, '默认跳过。确认是另一笔消费时，勾选要导入的记录。'),
    similar.map(({index,item,previous}) => h('label', {},
      h('input', {type:'checkbox', onchange:e => {
        if(e.target.checked) selected.add(index); else selected.delete(index);
        update();
      }}),
      h('span',{},h('strong',{},m.signedMoney(item)),h('span',{},`导入 · ${item.time.replace('T',' ')} · ${item.merchant}`),
        h('span',{class:'muted'},`${m.originOf(previous)} · ${previous.time.replace('T',' ')} · ${previous.merchant}`))
    ))) : null;
  update();
  confirm.addEventListener('click', () => commit(confirm, cancel, error, revision, [...selected], list));
  card(
    heading, h('p', { class: 'import-file-name' }, file.name),
    summary, warnings(notes), list, error,
    h('div', { class: 'import-actions' }, (added > 0 || similar.length > 0) && confirm, cancel),
    rows?.length > 0 && h('div', { class: 'preview-rows' }, h('h3', { class: 'panel-note' }, added > rows.length ? `待新增的前 ${rows.length} 笔` : '待新增的流水'),
      h('ul', {}, rows.map(e => h('li', {}, categoryIcon(e.category), h('span', { class: 'who' }, e.merchant), h('span', { class: 'num' }, m.signedMoney(e)),
        h('span', { class: 'meta' }, [e.time.replace('T', ' ').slice(0, 16), m.KINDS[e.kind], e.category, e.note].filter(Boolean).join(' · '))))))
  );
}

async function commit(button, cancel, error, revision, selected, list) {
  if (list) list.disabled=true;
  if (committing) return;
  const mine = ++job;
  committing = true; error.hidden = true; cancel.disabled = true; setBusy(button, true, '正在导入');
  let result;
  try {
    result = await api.importFile(file, true, revision, selected, book);
  } catch (err) {
    if (mine !== job) return;
    committing = false;
    if (list) list.disabled=false;
    cancel.disabled = false; setBusy(button, false);
    error.textContent = `${err.message || '导入没有完成。'} 可重试，或重新选择文件核对。`;
    error.hidden = false;
    ctx.refresh();
    return;
  }
  if (mine !== job) return;
  committing = false;
  const fresh = await ctx.refresh();
  if (mine !== job) return;
  working = false;
  const month = result.month;
  card(icon('check'), h('h2', {}, `已导入 ${result.added} 笔`),
    h('p', { class: 'muted' }, `${result.skipped ? `跳过 ${result.skipped} 笔。` : ''}${fresh ? '合计已更新。' : '列表暂未刷新，请稍后点刷新。'}`),
    warnings(result.warnings),
    h('div', { class: 'import-actions' }, month && h('button', { type: 'button', class: 'btn primary', onclick: () => { resetImporter(); ctx.openMonth(month); } }, '查看明细'), again('继续导入')));
}
