// 年账单，以及它与月度总览共用的几个展示块。
// 年份不单独存状态，始终取当前月份所在的年，返回总览和进入明细时口径一致。
import { h, icon, replace } from './dom.js';
import { setFilter } from './ledger.js';
import * as m from './model.js';

const HASH = '#year';
const BLANK = { chart: 'flow', table: false, spend: false, income: false };
const ui = { ...BLANK };
export const isYearOpen = () => location.hash === HASH;
export function resetYear() { Object.assign(ui, BLANK); }

const yearOf = text => text.slice(0, 4);
const lastMonth = entries => entries.reduce((max, e) => m.monthOf(e) > max ? m.monthOf(e) : max, m.thisMonth());
function monthsOf(list, year) {
  const groups = m.groupBy(list, m.monthOf);
  return Array.from({ length: 12 }, (_, i) => {
    const month = `${year}-${String(i + 1).padStart(2, '0')}`;
    return { month, ...m.summarize(groups.get(month) || []) };
  });
}

/* 共用 */
export function radios(name, options, current, change, label) {
  return h('fieldset', { class: 'segment' }, h('legend', { class: 'sr' }, label),
    options.map(([value, text]) => h('label', {},
      h('input', { type: 'radio', name, value, checked: value === String(current), data: { focus: `${name}:${value}` }, onchange: () => change(value) }),
      h('span', {}, text))));
}

export function cover({ name, label, note, sum, extra, className = '' }) {
  const text = m.money(sum.net);
  const part = (title, value) => h('div', {}, h('dt', {}, title), h('dd', { class: 'num' }, m.money(value)));
  return h('section', { class: `cover${className}`, 'aria-label': name },
    h('div', { class: 'cover-main' },
      h('h2', { class: 'cover-label' }, label),
      h('strong', { class: `cover-total${text.length > 11 ? ' long' : ''}` }, text.slice(0, -3), h('small', {}, text.slice(-3))),
      h('p', { class: 'cover-compare' }, note)),
    h('dl', { class: 'cover-parts' },
      part('支出', sum.expense), part('退款', sum.refund), part('收入', sum.income), part('结余', sum.balance),
      sum.sales_return > 0 && part('收入中已减销售退款', sum.sales_return)),
    extra);
}

const share = ratio => ratio < 0.01 ? '<1%' : `${Math.round(ratio * 100)}%`;
// rows: [{ name, net }]，净额不大于零的行只列金额，不参与占比。
export function categoryPanel({ title, rows, blank, negative = '退款', className = '', focus = 'cat', expanded, toggle, open }) {
  const total = rows.reduce((sum, r) => sum + Math.max(0, r.net), 0);
  const peak = Math.max(1, ...rows.map(r => r.net));
  const visible = expanded ? rows : rows.slice(0, 8);
  return h('section', { class: `panel${className}` },
    h('div', { class: 'panel-head' }, h('h2', {}, title)),
    rows.length ? h('ul', { class: 'cat-list' }, visible.map(r => h('li', {},
      h('button', { type: 'button', class: 'cat', title: r.name, data: { focus: `${focus}:${r.name}` }, onclick: () => open(r) },
        h('span', { class: 'cat-name' }, r.name),
        h('span', { class: 'cat-money num' }, m.money(r.net)),
        h('span', { class: 'cat-share num' }, r.net > 0 ? share(r.net / total) : r.net < 0 ? negative : '0%'),
        h('span', { class: 'cat-track', 'aria-hidden': 'true' }, r.net > 0 && h('i', { vars: { '--w': `${100 * r.net / peak}%` } }))))))
      : h('p', { class: 'muted' }, blank),
    rows.length > 8 && h('button', { type: 'button', class: 'text-btn', data: { focus: `${focus}-more` }, 'aria-expanded': String(Boolean(expanded)), onclick: toggle },
      expanded ? '收起' : `展开其余 ${rows.length - 8} 类`));
}

/* 总览里的入口 */
export function yearEntry(entries, month) {
  const year = yearOf(month);
  const list = entries.filter(e => yearOf(e.time) === year);
  const sum = m.summarize(list), rows = monthsOf(list, year);
  const peak = Math.max(1, ...rows.map(r => r.net));
  return h('a', { class: 'year-entry', href: HASH, data: { focus: 'year-open' } },
    h('span', { class: 'year-entry-text' },
      h('strong', {}, `${year}年账单`),
      h('span', {}, list.length
        ? [h('span', {}, '净支出 ', h('b', { class: 'num' }, m.money(sum.net))), h('span', {}, '结余 ', h('b', { class: 'num' }, m.money(sum.balance)))]
        : '这一年还没有流水')),
    list.length > 0 && h('span', { class: 'year-spark', 'aria-hidden': 'true' },
      rows.map(r => h('i', { class: r.month === month ? 'on' : null, vars: { '--h': `${Math.max(0, 100 * r.net / peak)}%` } }))),
    icon('right'));
}

/* 年账单 */
export function yearView(entries, month, actions, redraw) {
  const year = yearOf(month), last = lastMonth(entries);
  const list = entries.filter(e => yearOf(e.time) === year);
  const jump = y => { const target = `${y}-${month.slice(5)}`; actions.setMonth(target > last ? last : target); };
  const head = yearHead(entries, year, last, jump);
  if (!list.length) return [head, emptyYear(entries, year, jump, actions)];
  const openLedger = (next = {}) => { setFilter({ scope: 'year', ...next }); location.hash = 'ledger'; };
  const sum = m.summarize(list);
  const income = incomeRows(list);
  return [head,
    cover({ name: `${year}年汇总`, label: `${year}年净支出`, note: yearNote(entries, list, year, sum), sum, className: ' year-cover' }),
    flowPanel(monthsOf(list, year), last, actions, redraw),
    h('div', { class: `year-cats${income.length ? '' : ' single'}` },
      categoryPanel({ title: '全年花在哪里', rows: m.categories(list), blank: '这一年没有支出或退款。', focus: 'year-cat',
        expanded: ui.spend, toggle: () => { ui.spend = !ui.spend; redraw(); }, open: r => openLedger({ category: r.name }) }),
      income.length > 0 && categoryPanel({ title: '收入来自哪里', rows: income, negative: '冲减', className: ' income-panel', focus: 'year-income',
        expanded: ui.income, toggle: () => { ui.income = !ui.income; redraw(); }, open: r => openLedger({ category: r.name, kind: r.kind }) })),
    h('button', { type: 'button', class: 'btn year-all', data: { focus: 'year-all' }, onclick: () => openLedger() }, `查看全年 ${list.length} 笔流水`)];
}

function yearHead(entries, year, last, jump) {
  const first = entries.reduce((min, e) => yearOf(e.time) < min ? yearOf(e.time) : min, year);
  const end = Math.max(Number(yearOf(last)), Number(year)), now = Number(year);
  const years = Array.from({ length: end - Number(first) + 1 }, (_, i) => end - i);
  const step = (delta, name, label, disabled) => h('button', { type: 'button', class: 'icon-btn', disabled, 'aria-label': label, data: { focus: `year-${name}` }, onclick: () => jump(now + delta) }, icon(name));
  return h('div', { class: 'year-head' },
    h('a', { class: 'back', href: '#overview', data: { focus: 'year-back' } }, icon('left'), '返回总览'),
    h('div', { class: 'year-pick' },
      step(-1, 'left', '上一年', now <= Number(first)),
      h('label', { class: 'select' }, h('span', { class: 'sr' }, '年份'),
        h('select', { id: 'year-select', data: { focus: 'year-select' }, onchange: e => jump(e.currentTarget.value) },
          years.map(y => h('option', { value: String(y), selected: y === now }, `${y}年`))), icon('down')),
      step(1, 'right', '下一年', now >= end)));
}

function emptyYear(entries, year, jump, actions) {
  const near = [...new Set(entries.map(e => yearOf(e.time)))].sort((a, b) => Math.abs(a - year) - Math.abs(b - year))[0];
  return h('div', { class: 'empty' }, h('h2', {}, `${year}年没有流水`),
    h('p', {}, '补记的流水会按发生时间归到对应年份。'),
    h('div', { class: 'actions' },
      h('button', { type: 'button', class: 'btn primary', onclick: actions.create }, '记一笔'),
      h('button', { type: 'button', class: 'btn', onclick: () => jump(near) }, `查看${near}年`)));
}

// 今年只和去年同期比，避免拿半年去比整年。
function yearNote(entries, list, year, sum) {
  const current = year === yearOf(m.today());
  const limit = current ? m.today().slice(5) : '12-31';
  const before = String(Number(year) - 1), within = e => e.time.slice(5, 10) <= limit;
  const base = entries.filter(e => yearOf(e.time) === before && within(e));
  const notes = [];
  if (base.length) {
    const diff = m.summarize(list.filter(within)).net - m.summarize(base).net, label = current ? '去年同期' : '上一年';
    notes.push(diff === 0 ? `与${label}持平` : `比${label}${diff > 0 ? '多' : '少'} ${m.money(Math.abs(diff))}`);
  } else notes.push(`共 ${sum.count} 笔`);
  if (sum.income > 0 && sum.balance > 0) notes.push(`结余占收入 ${share(sum.balance / sum.income)}`);
  return notes.join('，');
}

// 销售退款冲减收入。它单独成类时会显示为负数，合计与年度收入一致。
function incomeRows(list) {
  const rows = list.filter(e => e.kind === 'income' || e.kind === 'sales_return');
  return [...m.groupBy(rows, e => e.category)].map(([name, items]) => {
    const kinds = new Set(items.map(e => e.kind));
    return { name, net: m.summarize(items).income, kind: kinds.size === 1 ? items[0].kind : '' };
  }).sort((a, b) => b.net - a.net || a.name.localeCompare(b.name, 'zh-CN'));
}

const SERIES = {
  flow: [['net', '净支出', 'out'], ['income', '收入', 'in']],
  balance: [['balance', '结余', 'bal']]
};
function flowPanel(rows, last, actions, redraw) {
  const series = SERIES[ui.chart];
  const axis = m.scale(rows.flatMap(r => series.map(([key]) => r[key])));
  const y = v => 100 * (v - axis.min) / (axis.max - axis.min);
  const reading = h('p', { class: 'trend-read' });
  const read = (title, values) => replace(reading, h('span', { class: 'muted' }, title),
    series.map(([, label], i) => h('span', {}, `${label} `, h('strong', { class: 'num' }, m.money(values[i])))));
  const show = r => read(m.monthLabel(r.month), series.map(([key]) => r[key]));
  // 平时显示月均，只算有流水的完整月份。
  const full = rows.filter(r => r.count && r.month < m.thisMonth());
  const rest = () => full.length
    ? read('月均', series.map(([key]) => Math.round(full.reduce((sum, r) => sum + r[key], 0) / full.length)))
    : read('合计', series.map(([key]) => rows.reduce((sum, r) => sum + r[key], 0)));
  rest();
  const drill = r => { actions.setMonth(r.month); location.hash = 'overview'; };
  const bar = (r, [key, , cls]) => r[key] !== 0 && h('i', {
    class: `${cls}${r[key] < 0 ? ' neg' : ''}`, vars: { '--b': `${y(Math.min(0, r[key]))}%`, '--h': `${y(Math.abs(r[key])) - y(0)}%` }
  });

  return h('section', { class: 'panel year-flow', 'aria-label': '十二个月收支' },
    h('div', { class: 'panel-head' }, h('h2', {}, '十二个月'),
      radios('year-chart', [['flow', '收支对比'], ['balance', '每月结余']], ui.chart, v => { ui.chart = v; redraw(); }, '图表内容')),
    ui.chart === 'flow' && h('p', { class: 'legend', 'aria-hidden': 'true' }, series.map(([, label, cls]) => h('span', { class: cls }, label))),
    reading,
    axis ? h('div', { class: 'trend year-chart', onpointerleave: rest },
      axis.ticks.map(t => h('div', { class: `tick${t === 0 ? ' zero' : ''}`, 'aria-hidden': 'true', vars: { '--y': `${y(t)}%` } }, h('span', {}, m.shortMoney(t)))),
      h('div', { class: 'trend-cols', vars: { '--n': '12' } }, rows.map(r => h('button', {
        type: 'button', class: 'col year-col', disabled: r.month > last, data: { focus: `year-col:${r.month}` },
        'aria-label': `${m.monthLabel(r.month)}，净支出 ${m.money(r.net)}，收入 ${m.money(r.income)}，结余 ${m.money(r.balance)}，查看当月`,
        onpointerenter: () => show(r), onfocus: () => show(r), onblur: rest, onclick: () => drill(r)
      }, series.map(s => bar(r, s)), h('span', { 'aria-hidden': 'true' }, Number(r.month.slice(5)))))))
      : h('p', { class: 'muted' }, ui.chart === 'flow' ? '这一年没有收支。' : '这一年收支相抵，没有结余。'),
    h('p', { class: 'panel-note' }, '点月份查看当月账目。'),
    h('details', { open: ui.table, ontoggle: e => { ui.table = e.currentTarget.open; } },
      h('summary', { data: { focus: 'year-table' } }, '查看各月数字'),
      h('div', { class: 'table-wrap' }, h('table', {},
        h('thead', {}, h('tr', {}, ['月份', '净支出', '收入', '结余'].map(t => h('th', { scope: 'col' }, t)))),
        h('tbody', {}, rows.filter(r => r.month <= last).map(r => h('tr', {}, h('th', { scope: 'row' }, `${Number(r.month.slice(5))}月`),
          [r.net, r.income, r.balance].map(v => h('td', { class: 'num' }, m.money(v))))))))));
}
