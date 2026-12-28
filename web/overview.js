import { $, categoryIcon, h, icon, replace, svg } from './dom.js';
import { buildForm, closeSheet, showSheet } from './forms.js';
import * as m from './model.js';
import { categoryPanel, cover, isYearOpen, radios, resetYear, yearEntry, yearView } from './year.js';

const MEASURES = { net: '净支出', income: '收入', balance: '结余' };
const trend = { span: 12, measure: 'net', table: false };
let expanded = false, yearShown = false;
export function resetOverview() { Object.assign(trend, { span: 12, measure: 'net', table: false }); expanded = false; resetYear(); }

export function renderOverview(root, state, actions) {
  const { entries, month } = state;
  const book = bookSwitch(state.book, actions);
  if (!entries.length) return replace(root, book, emptyBook(actions));
  const redraw = () => renderOverview(root, state, actions);
  // 年账单用 #year 打开，浏览器后退即可回到总览。
  const year = isYearOpen(), switched = year !== yearShown;
  const focused = switched && root.contains(document.activeElement);
  yearShown = year;
  if (year) {
    const list = entries.filter(e => e.time.startsWith(month.slice(0, 5)));
    replace(root, book, h('div', { class: 'year-bill' }, yearView(entries, month, actions, redraw),
      list.some(e => e.kind === 'expense') && largest(list, actions)));
  } else {
    const list = entries.filter(e => m.monthOf(e) === month);
    const spent = list.some(e => e.kind === 'expense');
    replace(root, book, h('div', { class: 'overview-grid' }, monthCover(entries, list, month), dailyPanel(entries, list, month),
      list.length ? [categoryPanel({
        title: '花在哪里', rows: m.categories(list), blank: '这个月没有支出或退款。',
        expanded, toggle: () => { expanded = !expanded; redraw(); }, open: r => actions.openCategory(r.name)
      }), calendar(list, month, actions)] : emptyMonth(entries, month, actions),
      spent && largest(list, actions), trendPanel(entries, month, actions, redraw, !spent)));
  }
  if (!switched) return;
  window.scrollTo(0, 0);
  if (focused) $(`[data-focus="${year ? 'year-back' : 'year-open'}"]`, root)?.focus({ preventScroll: true });
}

/* 账本 */
function bookSwitch(book, actions) {
  return h('button', { type: 'button', class: 'book-switch', title: book.name, 'aria-haspopup': 'dialog', 'aria-label': `当前账本：${book.name}，切换账本`, data: { focus: 'book' }, onclick: actions.chooseBook },
    h('span', { class: 'book-text' }, h('strong', {}, book.name)),
    book.kind === 'company' && h('span', { class: 'tag' }, '公司'), icon('down'));
}

const bookName = value => ({
  name: 'name', label: '账本名称', autocomplete: 'off', trim: true, value, hint: '1 到 32 个字，例如公司简称。',
  check: v => !v ? '请填写账本名称。' : [...v].length > 32 ? '账本名称最多 32 个字。' : ''
});
// ctx: current() / books() / load() / keep(books) / create(name) / rename(book, name) / enter(book, alive)
export function openBooks(ctx) {
  let books = ctx.books(), loading = false, unread = false, composing = false, entering = null, note = '', done = '', job = 0;
  const root = h('div', { class: 'books' });
  const alive = () => root.isConnected && $('#sheet').open;
  const heading = text => h('h2', { id: 'sheet-title' }, text);

  function draw() {
    const busy = entering !== null, current = ctx.current().id;
    if (busy) root.dataset.busy = ''; else delete root.dataset.busy;
    replace(root, h('h2', { id: 'sheet-title', class: 'sr' }, '选择账本'),
      note && h('p', { class: 'notice error', role: 'alert' }, note),
      done && h('p', { class: 'muted book-done', role: 'status' }, done),
      h('ul', { class: 'book-list' }, books.map(b => h('li', {}, h('button', {
        type: 'button', class: 'book-item', title: b.name, 'aria-current': b.id === current ? 'true' : null, 'aria-disabled': busy ? 'true' : null,
        data: { focus: `pick:${b.id}` }, onclick: () => pick(b)
      }, icon(b.kind === 'company' ? 'company' : 'overview'),
        h('span', { class: 'book-label' }, h('span', {}, b.name), h('small', {}, b.kind === 'company' ? '公司' : '个人')),
        entering === b.id ? h('small', { role: 'status' }, '正在打开') : b.id === current && icon('check')),
      h('button', { type: 'button', class: 'icon-btn', disabled: busy, title: '重命名', 'aria-label': `重命名账本“${b.name}”`, data: { focus: `rename:${b.id}` }, onclick: () => rename(b) }, icon('edit'))))),
      unread && !loading && h('button', { type: 'button', class: 'text-btn', disabled: busy, data: { focus: 'retry' }, onclick: () => fetchBooks() }, '重试'),
      loading && h('p', { class: 'muted', role: 'status' }, '正在读取账本列表'),
      h('button', { type: 'button', class: 'book-item book-new', disabled: busy, data: { focus: 'create' }, onclick: compose }, icon('plus'), h('span', { class: 'book-label' }, '新建公司账本')));
  }

  async function fetchBooks(message = '') {
    const mine = ++job;
    loading = true; unread = false; note = message; draw();
    try {
      const next = await ctx.load();
      if (mine !== job || !alive()) return;
      books = next; ctx.keep(books);
    } catch (err) {
      if (mine !== job || !alive()) return;
      unread = true; note = `${message}账本列表没有读出来。${err.message}`;
    }
    loading = false;
    if (!composing) draw();
  }

  async function pick(book) {
    if (entering !== null) return;
    if (book.id === ctx.current().id) return closeSheet();
    entering = book.id; note = done = ''; draw();
    try { await ctx.enter(book, alive); }
    catch (err) {
      if (!alive()) return;
      entering = null;
      note = `没有打开“${book.name}”，仍在“${ctx.current().name}”。${err.message}`;
      draw();
      $(`[data-focus="pick:${book.id}"]`, root)?.focus();
    }
  }

  function compose() {
    composing = true; note = done = '';
    replace(root, heading('新建公司账本'), buildForm({
      className: 'book-form', action: '新建并打开', busy: '正在新建', cancel: () => back('create'),
      fields: [bookName()],
      async onsubmit({ name }) {
        let book;
        try { book = await ctx.create(name); }
        catch (err) {
          if (err.status >= 400 && err.status < 500) throw err;
          if (!alive()) return;
          // 没收到结果时服务端可能已经建好，先核对列表，避免重复新建。
          composing = false;
          return fetchBooks('没有收到新建结果，账本可能已经建好，请先核对列表。');
        }
        if (!alive()) return;
        job++; loading = false; composing = false;
        books = [...books.filter(b => b.id !== book.id), book]; ctx.keep(books);
        await pick(book);
      }
    }));
    $('input', root).focus();
  }
  function back(focus) { composing = false; draw(); $(`[data-focus="${focus}"]`, root)?.focus(); }

  function rename(book) {
    const focus = `rename:${book.id}`;
    composing = true; note = done = '';
    replace(root, heading('重命名账本'),
      h('p', { class: 'muted book-done' }, `正在修改${book.kind === 'company' ? '公司' : '个人'}账本“${book.name}”的名称，不影响你的昵称和流水。`),
      buildForm({
        className: 'book-form', action: '保存名称', busy: '正在保存', cancel: () => back(focus),
        fields: [{ ...bookName(book.name), label: '新的账本名称', hint: '1 到 32 个字。' }],
        async onsubmit({ name }) {
          if (name === book.name) return back(focus);
          let saved;
          try { saved = await ctx.rename(book, name); }
          catch (err) {
            if (err.status === 409) return conflict(book, err);
            if (err.status >= 400 && err.status < 500) throw err;
            if (!alive()) return;
            composing = false;
            const checked = fetchBooks('没有收到重命名结果，请核对列表里的名称。');
            $('[data-focus="create"]', root).focus();
            return checked;
          }
          job++; loading = false;
          books = ctx.books().map(b => b.id === saved.id ? saved : b);
          if (!books.some(b => b.id === saved.id)) books.push(saved);
          ctx.keep(books);
          if (!alive()) return;
          done = `已将“${book.name}”改为“${saved.name}”。`;
          back(focus);
        }
      }));
    const input = $('input', root);
    input.focus(); input.select();
  }
  // 409 可能是重名，也可能是别处已经改过名。重新读列表来区分，后一种不直接覆盖。
  async function conflict(book, err) {
    let next;
    try { next = await ctx.load(); } catch { throw err; }
    job++; loading = false;
    books = next; ctx.keep(books);
    const now = books.find(b => b.id === book.id);
    if (now?.name === book.name) throw err;
    if (!alive()) return;
    note = now ? `“${book.name}”已在别处改名为“${now.name}”，这次没有修改。` : err.message;
    back(`rename:${book.id}`);
  }

  // 电脑贴着侧栏按钮，手机贴着总览按钮，窗口变宽变窄后重新对齐。
  showSheet(root, () => [...document.querySelectorAll('.book-switch')].find(b => b.offsetParent));
  fetchBooks();
  $(`[data-focus="pick:${ctx.current().id}"]`, root)?.focus();
}

function emptyBook(actions) {
  return h('div', { class: 'empty' },
    h('h2', {}, '还没有流水'),
    h('p', {}, '先记下第一笔，或导入账单。月度合计、分类和趋势会从流水自动算出。'),
    h('div', { class: 'actions' },
      h('button', { type: 'button', class: 'btn primary', onclick: actions.create }, '记一笔'),
      h('a', { href: '#import', class: 'btn' }, '导入账单')));
}

function emptyMonth(entries, month, actions) {
  const near = [...entries].sort(m.newestFirst).map(m.monthOf);
  const target = near.find(x => x < month) || near[near.length - 1];
  return h('div', { class: 'empty' },
    h('h2', {}, `${m.monthLabel(month)}没有流水`),
    h('p', {}, '补记的流水会按发生时间归到对应月份。'),
    h('div', { class: 'actions' },
      h('button', { type: 'button', class: 'btn primary', onclick: actions.create }, '记一笔'),
      h('button', { type: 'button', class: 'btn', onclick: () => actions.setMonth(target) }, `查看${m.monthLabel(target)}`)));
}

function monthCover(entries, list, month) {
  const s = m.summarize(list);
  const compare = m.comparison(entries, month);
  const note = !compare ? `共 ${s.count} 笔`
    : compare.diff === 0 ? `与${compare.label}持平`
    : `比${compare.label}${compare.diff > 0 ? '多' : '少'} ${m.money(Math.abs(compare.diff))}`;
  return cover({ name: `${m.monthLabel(month)}汇总`, label: month === m.thisMonth() ? '本月净支出' : `${Number(month.slice(5))}月净支出`, note, sum: s });
}

function calendar(list, month, actions) {
  const { count, offset } = m.monthDays(month);
  const days = m.groupBy(list, m.dayOf);
  const sums = new Map([...days].map(([day, items]) => [day, m.summarize(items)]));
  // 按当月各天的名次分深浅，一笔房租不会让其他日子全部变成同一色。
  const nets = [...sums.values()].map(s => s.net).filter(v => v > 0);
  const cells = [...'一二三四五六日'].map(w => h('div', { class: 'week', 'aria-hidden': 'true' }, w));
  for (let i = 0; i < offset; i++) cells.push(h('div', { 'aria-hidden': 'true' }));
  for (let d = 1; d <= count; d++) {
    const day = `${month}-${String(d).padStart(2, '0')}`;
    const s = sums.get(day);
    const now = day === m.today() ? ' today' : '';
    if (!s) { cells.push(h('div', { class: `day${now}` }, h('span', {}, d))); continue; }
    const level = s.net > 0 ? Math.ceil(4 * nets.filter(v => v <= s.net).length / nets.length) : 0;
    const shown = s.net > 0 ? m.shortMoney(s.net) : s.balance > 0 ? `+${m.shortMoney(s.balance)}` : '0';
    const full = `${m.dayLabel(day)}，净支出 ${m.money(s.net)}${s.income ? `，收入 ${m.money(s.income)}` : ''}，${s.count} 笔`;
    cells.push(h('button', { type: 'button', class: `day l${level}${now}${shown.length >= 5 ? ' compact' : ''}`, title: full, 'aria-label': full, data: { focus: day }, onclick: () => actions.openDay(day) },
      h('span', {}, d), h('b', {}, shown)));
  }
  return h('section', { class: 'panel calendar-panel' },
    h('div', { class: 'panel-head' }, h('h2', {}, '每日支出')),
    h('div', { class: 'calendar' }, cells),
    h('p', { class: 'panel-note' }, '颜色越醒目，当天花得越多。点日期查看明细。'));
}

// 每天累计花到多少，和上月同一天对照。
function dailyPanel(entries, list, month) {
  const before = m.shiftMonth(month, -1);
  const running = (items, days) => {
    const sums = Array(days).fill(0);
    for (const e of items) sums[Number(e.time.slice(8, 10)) - 1] += m.summarize([e]).net;
    for (let i = 1; i < days; i++) sums[i] += sums[i - 1];
    return sums;
  };
  const count = m.monthDays(month).count, now = month === m.thisMonth();
  // 本月只画到今天；记了日期更晚的流水时，画到那一天。
  const last = now ? list.reduce((max, e) => Math.max(max, Number(e.time.slice(8, 10))), Number(m.today().slice(8))) : count;
  const rest = now ? Math.min(last, Number(m.today().slice(8))) : last;
  const mine = running(list, count).slice(0, last);
  const past = entries.filter(e => m.monthOf(e) === before);
  const base = past.length ? running(past, m.monthDays(before).count) : [];
  const axis = m.scale([...mine, ...base]);
  const span = Math.max(count, base.length);
  const x = day => 100 * (day - 1) / (span - 1), y = v => 100 * (v - axis.min) / (axis.max - axis.min);
  const name = key => `${Number(key.slice(5))}月`;
  const own = h('strong', { class: 'num' }), other = h('strong', { class: 'num' }), when = h('span', { class: 'muted' });
  const plot = h('div', { class: 'daily-plot' });
  const read = day => {
    when.textContent = `到${day}日`;
    own.textContent = m.money(mine[day - 1]);
    if (base.length) other.textContent = m.money(base[Math.min(day, base.length) - 1]);
    if (!axis) return;
    plot.style.setProperty('--x', `${x(day)}%`);
    plot.style.setProperty('--y', `${y(mine[day - 1])}%`);
  };
  read(rest);
  const head = [h('div', { class: 'panel-head' }, h('h2', {}, '累计支出')),
    h('p', { class: 'trend-read daily-read' }, when, h('span', { class: 'own' }, `${name(month)} `, own), base.length > 0 && h('span', { class: 'other' }, `${name(before)} `, other))];
  if (!axis) return h('section', { class: 'panel daily-panel' }, head, h('p', { class: 'muted' }, '净支出为零，没有可画的走势。'));
  const line = sums => sums.map((v, i) => `${i ? 'L' : 'M'}${x(i + 1).toFixed(2)} ${(100 - y(v)).toFixed(2)}`).join('');
  const zero = (100 - y(0)).toFixed(2);
  plot.append(svg('svg', { viewBox: '0 0 100 100', preserveAspectRatio: 'none', 'aria-hidden': 'true' },
    svg('path', { class: 'area', d: `${line(mine)}L${x(last).toFixed(2)} ${zero}L0 ${zero}Z` }),
    base.length > 0 && svg('path', { class: 'base', d: line(base) }),
    svg('path', { class: 'mine', d: line(mine) })), h('i', { class: 'daily-dot', 'aria-hidden': 'true' }));
  const follow = e => {
    const box = plot.getBoundingClientRect();
    read(Math.min(last, Math.max(1, Math.round((e.clientX - box.left) / box.width * (span - 1)) + 1)));
  };
  return h('section', { class: 'panel daily-panel' }, head,
    h('div', { class: 'trend daily', onpointermove: follow, onpointerdown: follow, onpointerleave: () => read(rest) },
      axis.ticks.map(t => h('div', { class: `tick${t === 0 ? ' zero' : ''}`, 'aria-hidden': 'true', vars: { '--y': `${y(t)}%` } }, h('span', {}, m.shortMoney(t)))),
      plot,
      [1, 8, 15, 22, 29].filter(d => d <= span).map(d => h('span', { class: 'daily-day', 'aria-hidden': 'true', vars: { '--x': `${x(d)}%` } }, `${d}日`))));
}

function trendPanel(entries, month, actions, redraw, full) {
  // 选中月份在最近区间内时窗口不动，点柱子不会让图表跳位。
  const latest = m.thisMonth();
  const end = month <= latest && month > m.shiftMonth(latest, -trend.span) ? latest : month;
  const groups = m.groupBy(entries, m.monthOf);
  const rows = Array.from({ length: trend.span }, (_, i) => {
    const key = m.shiftMonth(end, i - trend.span + 1);
    return { month: key, ...m.summarize(groups.get(key) || []) };
  });
  // 刚开始记账时不留一排空月份，至少保留 6 个月；选中的月份始终在内。
  while (rows.length > 6 && !rows[0].count && rows[0].month < month) rows.shift();
  const values = rows.map(r => r[trend.measure]);
  const axis = m.scale(values);
  const label = MEASURES[trend.measure];
  const name = h('span', { class: 'muted' }), amount = h('strong', { class: 'num' });
  const read = row => { name.textContent = `${m.monthLabel(row.month)}${label}`; amount.textContent = m.money(row[trend.measure]); };
  // 平时显示月均（有流水的完整月份），指到某月时显示该月。
  const past = rows.filter(r => r.count && r.month < latest);
  const rest = () => {
    if (!past.length) return read(rows.find(r => r.month === month) || rows[rows.length - 1]);
    name.textContent = `月均${label}（不含本月）`;
    amount.textContent = m.money(Math.round(past.reduce((sum, r) => sum + r[trend.measure], 0) / past.length));
  };
  rest();
  const y = v => 100 * (v - axis.min) / (axis.max - axis.min);

  return h('section', { class: `panel trend-panel${full ? ' full' : ''}` },
    h('div', { class: 'panel-head' }, h('h2', {}, '每月变化'), yearEntry(month)),
    h('div', { class: 'trend-tools' },
      radios('measure', Object.entries(MEASURES), trend.measure, v => { trend.measure = v; redraw(); }, '指标'),
      radios('span', [['6', '6 个月'], ['12', '12 个月']], trend.span, v => { trend.span = Number(v); redraw(); }, '区间')),
    h('p', { class: 'trend-read' }, name, amount),
    axis ? h('div', { class: 'trend', onpointerleave: () => rest() },
      axis.ticks.map(t => h('div', { class: `tick${t === 0 ? ' zero' : ''}`, 'aria-hidden': 'true', vars: { '--y': `${y(t)}%` } }, h('span', {}, m.shortMoney(t)))),
      h('div', { class: 'trend-cols', vars: { '--n': String(rows.length) } }, rows.map((r, i) => {
        const v = values[i];
        return h('button', {
          type: 'button', class: `col${v < 0 ? ' neg' : ''}`, 'aria-pressed': String(r.month === month), data: { focus: `col:${r.month}` },
          'aria-label': `${m.monthLabel(r.month)}，${label} ${m.money(v)}`,
          onpointerenter: () => read(r), onfocus: () => read(r), onblur: () => rest(), onclick: () => actions.setMonth(r.month)
        }, v !== 0 && h('i', { vars: { '--b': `${y(Math.min(0, v))}%`, '--h': `${y(Math.abs(v)) - y(0)}%` } }),
          h('span', { 'aria-hidden': 'true' }, Number(r.month.slice(5)) + (rows.length <= 6 ? '月' : '')));
      })))
      : h('p', { class: 'muted' }, `这段时间没有${label}。`),
    h('details', { open: trend.table, ontoggle: e => { trend.table = e.currentTarget.open; } },
      h('summary', { data: { focus: 'trend-table' } }, '查看各月数字'),
      h('div', { class: 'table-wrap' }, h('table', {},
        h('thead', {}, h('tr', {}, ['月份', '净支出', '收入', '结余'].map(t => h('th', { scope: 'col' }, t)))),
        h('tbody', {}, [...rows].reverse().map(r => h('tr', {}, h('th', { scope: 'row' }, m.monthLabel(r.month)),
          [r.net, r.income, r.balance].map(v => h('td', { class: 'num' }, m.money(v))))))))));
}

function largest(list, actions) {
  const top = list.filter(e => e.kind === 'expense').sort((a, b) => b.cents - a.cents || m.newestFirst(a, b)).slice(0, 5);
  return h('section', { class: 'panel largest-panel' },
    h('div', { class: 'panel-head' }, h('h2', {}, '最大几笔支出')),
    h('ul', {}, top.map(e => h('li', {}, h('button', { type: 'button', class: 'entry', title: e.merchant, data: { focus: `top:${e.id}` }, onclick: () => actions.edit(e) },
      categoryIcon(e.category),
      h('span', { class: 'e-merchant' }, e.merchant),
      h('span', { class: 'e-money num' }, m.money(e.cents)),
      h('span', { class: 'e-meta' }, `${m.dayLabel(m.dayOf(e))} · ${e.category}`))))));
}
