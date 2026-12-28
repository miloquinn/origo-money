import { $, categoryIcon, h, icon, replace } from './dom.js';
import * as m from './model.js';

const PAGE = 200;
const BLANK = { query: '', scope: 'month', kind: '', category: '', channel: '', day: '', pending: false };
const filter = { ...BLANK };
let limit = PAGE, categoryKey = null, channelKey = null, redraw = () => {};

/* 渠道只从备注里的凭据判断，如“微信123”“招行第2页第5笔”“工行3月归集”。判断不出就归为未标明，不猜。 */
const UNKNOWN = 'unknown';
const CHANNELS = [
  ['wechat', '微信支付', '微信|财付通', '微', './wechat_pay.png'],
  ['alipay', '支付宝', '支付宝', '支', './alipay.png'],
  ['jd', '京东支付', '京东(?:支付|白条)', '京', './jd_pay.png'],
  ['douyin', '抖音支付', '抖音(?:支付|月付)', '抖', './douyin_pay.png'],
  ['unionpay', '云闪付', '云闪付', '云'],
  ['cmb', '招商银行', '招行|招商银行', '招'],
  ['abc', '农业银行', '农行|(?:中国)?农业银行', '农'],
  ['icbc', '工商银行', '工行|(?:中国)?工商银行', '工'],
  ['ccb', '建设银行', '建行|(?:中国)?建设银行', '建'],
  ['boc', '中国银行', '中行|中国银行', '中'],
  ['bocom', '交通银行', '交行|交通银行', '交'],
  ['psbc', '邮储银行', '邮储(?:银行)?|(?:中国)?邮政储蓄银行', '邮'],
  ['spdb', '浦发银行', '浦发(?:银行)?', '浦'],
  ['cib', '兴业银行', '兴业银行', '兴'],
  ['citic', '中信银行', '中信银行', '信'],
  ['ceb', '光大银行', '光大银行', '光'],
  ['cmbc', '民生银行', '民生银行', '民'],
  ['pab', '平安银行', '平安银行', '平'],
  ['cgb', '广发银行', '广发银行', '广'],
  ['cash', '现金', '现金', '现']
].map(([id, name, alias, mark, image]) => {
  const words = '(?:支付|付款|收款|扫码|转账|红包|零钱|余额|提现|账单|流水|凭据|凭证|回单|对账单|明细|订单|交易|记录|单号|编号|尾号|信用卡|储蓄卡|借记卡|银行卡|卡|归集|月归集)*';
  // 后面跟着页码、笔号、月份，或独立成段，才算凭据；“微信聊天约好”不算。
  return { id, name, mark, image, wallet: Boolean(image) || id === 'unionpay', test: new RegExp(`(?:${alias})${words}(?:[\\s:#(\\[_.-]*(?:第|No|\\d)|(?=$|[\\s,;:。、/|+()\\[\\]【】·-]))`, 'i') };
});
const channelById = new Map(CHANNELS.map(c => [c.id, c]));
const channelCache = new Map(); // 备注 → 付款入口和出钱的银行，离开账本时清空
function readChannel(entry) {
  const note = entry.note || '';
  if (channelCache.has(note)) return channelCache.get(note);
  const text = m.dropPending(note).normalize('NFKC');
  // 钱包是付款入口，银行是出钱的卡。同类提到几个时，以最先写的凭据为准。
  const pick = wallet => {
    let hit, first = Infinity;
    for (const c of CHANNELS) if (c.wallet === wallet) {
      const at = text.search(c.test);
      if (at >= 0 && at < first) { hit = c.id; first = at; }
    }
    return hit;
  };
  const wallet = pick(true), bank = pick(false);
  const found = { entry: wallet || bank || UNKNOWN, bank: wallet && bank !== 'cash' ? bank : undefined };
  channelCache.set(note, found);
  return found;
}
const channelOf = entry => readChannel(entry).entry;
const channelName = id => channelById.get(id)?.name || '未标明渠道';
function channelMark(id) {
  const c = channelById.get(id);
  if (!c) return null;
  const letter = () => h('span', { class: 'e-channel', role: 'img', 'aria-label': c.name, data: { channel: id } }, c.mark);
  return c.image ? h('img', { class: 'e-channel', src: c.image, alt: c.name, width: 14, height: 14, data: { channel: id }, onerror: e => e.currentTarget.replaceWith(letter()) }) : letter();
}

export function setupLedger(render) {
  redraw = render;
  const change = () => { limit = PAGE; render(); };
  $('#filter-category').closest('.select').after(h('label', { class: 'select' }, h('span', { class: 'sr' }, '渠道'),
    h('select', { id: 'filter-channel', onchange: e => { filter.channel = e.currentTarget.value; change(); } }), icon('down')));
  $('#filter-open').addEventListener('click', () => openFilters($('#filter-open').getAttribute('aria-expanded') !== 'true'));
  let timer;
  $('#search').addEventListener('input', e => {
    clearTimeout(timer);
    timer = setTimeout(() => { filter.query = $('#search').value; change(); }, e.isComposing ? 260 : 100);
  });
  $('#filter-kind').addEventListener('change', e => { filter.kind = e.target.value; change(); });
  $('#filter-category').addEventListener('change', e => { filter.category = e.target.value; change(); });
  $('#filter-pending').addEventListener('click', () => { filter.pending = !filter.pending; change(); });
  document.querySelectorAll('[name="scope"]').forEach(r => r.addEventListener('change', () => { filter.scope = r.value; filter.day = ''; change(); }));
}

export function setFilter(next = {}) {
  Object.assign(filter, BLANK, next);
  limit = PAGE;
  $('#search').value = filter.query;
  $('#filter-kind').value = filter.kind;
  $(`[name="scope"][value="${filter.scope}"]`).checked = true;
  $('#filter-pending').setAttribute('aria-pressed', String(filter.pending));
  categoryKey = channelKey = null;
}
// 只影响手机：筛选项平时收在按钮里。
function openFilters(on) {
  $('#filter-open').setAttribute('aria-expanded', String(on));
  $('#filters').classList.toggle('open', on);
}
export function clearDay() { filter.day = ''; limit = PAGE; }
export function resetLedger() { setFilter(); openFilters(false); channelCache.clear(); $('#filter-channel').replaceChildren(); $('#ledger-list').replaceChildren(); $('#ledger-summary').replaceChildren(); $('#filter-category').replaceChildren(); $('#pending-count').textContent = ''; }

function syncCategories(entries) {
  const names = [...new Set(entries.map(e => e.category))].sort((a, b) => a.localeCompare(b, 'zh-CN'));
  if (filter.category && !names.includes(filter.category)) names.unshift(filter.category);
  const key = JSON.stringify(names);
  const select = $('#filter-category');
  if (key !== categoryKey) {
    categoryKey = key;
    select.replaceChildren(h('option', { value: '' }, '所有分类'), ...names.map(n => h('option', { value: n }, n)));
  }
  select.value = filter.category;
}
// 只列当前账本出现过的渠道。
function syncChannels(entries) {
  const used = new Set(entries.map(channelOf));
  if (filter.channel) used.add(filter.channel);
  const ids = [...CHANNELS.map(c => c.id), UNKNOWN].filter(id => used.has(id));
  const key = ids.join();
  const select = $('#filter-channel');
  if (key !== channelKey) {
    channelKey = key;
    select.replaceChildren(h('option', { value: '' }, '所有渠道'), ...ids.map(id => h('option', { value: id }, channelName(id))));
  }
  select.value = filter.channel;
}

export function renderLedger(state, actions) {
  const { entries, month } = state;
  syncCategories(entries); syncChannels(entries);
  const period = filter.scope === 'all' ? '' : filter.scope === 'year' ? month.slice(0, 5) : month;
  const matched = entries.filter(e => e.time.startsWith(period) && (!filter.day || m.dayOf(e) === filter.day) && (!filter.kind || e.kind === filter.kind)
    && (!filter.category || e.category === filter.category) && (!filter.channel || channelOf(e) === filter.channel) && m.matches(e, filter.query));
  // 笔数随其他筛选变化，不受待核对开关自身影响。
  const pending = matched.filter(e => m.isPending(e.note));
  $('#filter-pending').setAttribute('aria-pressed', String(filter.pending));
  $('#pending-count').textContent = `${pending.length} 笔`;
  $('#filter-count').textContent = [filter.scope !== 'month', filter.kind, filter.category, filter.channel, filter.pending].filter(Boolean).length || '';
  const list = (filter.pending ? pending : matched).sort(m.newestFirst);
  const filtered = Boolean(filter.day || filter.kind || filter.category || filter.channel || filter.pending || filter.query.trim());
  const s = m.summarize(list);
  const figure = (label, value) => h('span', {}, `${label} `, h('b', { class: 'num' }, m.money(value)));

  replace($('#ledger-summary'),
    filter.day && h('button', { type: 'button', class: 'chip', 'aria-label': `取消只看${m.dayLabel(filter.day)}`, onclick: () => { clearDay(); redraw(); } }, m.dayLabel(filter.day), icon('close')),
    h('span', {}, `${list.length} 笔`),
    list.length && figure('净支出', s.net), list.length && figure('收入', s.income), s.transfer && figure('转账', s.transfer));

  const root = $('#ledger-list');
  if (!list.length) return replace(root, empty(entries, filtered, month, actions));
  const shown = list.slice(0, limit);
  const totals = new Map([...m.groupBy(list, m.dayOf)].map(([day, items]) => [day, m.summarize(items)]));
  const groups = [...m.groupBy(shown, m.dayOf)].map(([day, items]) => {
    const sum = totals.get(day);
    return h('section', { class: `day-group${sum.count === 1 ? ' one' : ''}` },
      h('div', { class: 'day-head' }, h('h3', {}, m.dayLabel(day, filter.scope === 'all')),
        h('span', { class: 'num' }, [(sum.expense || sum.refund) && `净支出 ${m.money(sum.net)}`, sum.income && `收入 ${m.money(sum.income)}`].filter(Boolean).join('　'))),
      h('ul', {}, items.map(e => h('li', {}, row(e, state.editingId === e.id, actions)))));
  });
  replace(root, groups, list.length > limit && h('div', { class: 'more' },
    h('button', { type: 'button', class: 'btn', data: { focus: 'more' }, onclick: () => { limit += PAGE; redraw(); } }, `继续显示，还有 ${list.length - limit} 笔`)));
}

const wide = window.matchMedia('(min-width: 700px)');
wide.addEventListener('change', () => redraw());

function row(e, current, actions) {
  const time = e.time.slice(11, 16);
  const cls = e.kind === 'income' || e.kind === 'refund' ? ' in' : e.kind === 'transfer' ? ' transfer' : '';
  const kind = m.isDue(e) ? '待收款' : e.kind === 'expense' ? '' : m.KINDS[e.kind];
  const channel = channelOf(e), mark = h('span', { class: 'e-mark' }, categoryIcon(e.category), channelMark(channel));
  const bank = readChannel(e).bank && channelName(readChannel(e).bank);
  const title = [e.merchant, e.category, e.note, channel !== UNKNOWN && channelName(channel), bank && `${bank}付款`, m.originOf(e)].filter(Boolean).join('\n');
  const money = h('span', { class: `e-money num${cls}` }, m.signedMoney(e));
  const cells = wide.matches
    ? [h('span', { class: 'e-meta e-time num' }, time), mark, h('span', { class: 'e-merchant' }, e.merchant), h('span', { class: 'e-meta' }, e.category),
      h('span', { class: 'e-meta e-note' }, e.note || ''), h('span', { class: 'e-kind' }, kind), money]
    : [mark, h('span', { class: 'e-merchant' }, e.merchant), money, h('span', { class: 'e-meta' }, [time, e.category, e.note].filter(Boolean).join(' · ')), kind && h('span', { class: 'e-kind' }, kind)];
  return h('button', { type: 'button', class: `entry${wide.matches ? ' columns' : ''}`, title, 'aria-current': current ? 'true' : null, data: { focus: `entry:${e.id}` }, onclick: () => actions.edit(e) }, cells);
}

function empty(entries, filtered, month, actions) {
  const place = filter.scope === 'year' ? `${Number(month.slice(0, 4))}年` : m.monthLabel(month);
  if (filtered) return h('div', { class: 'empty' }, h('h2', {}, '没有符合条件的流水'),
    h('p', {}, filter.scope !== 'all' ? `只查了${place}，可以扩大到全部月份。` : '换个关键词，或清除筛选再看。'),
    h('div', { class: 'actions' },
      filter.scope !== 'all' && h('button', { type: 'button', class: 'btn primary', onclick: () => { setFilter({ ...filter, scope: 'all', day: '' }); redraw(); } }, '查全部月份'),
      h('button', { type: 'button', class: 'btn', onclick: () => { setFilter({ scope: filter.scope }); redraw(); } }, '清除筛选')));
  return h('div', { class: 'empty' }, h('h2', {}, entries.length ? `${place}没有流水` : '还没有流水'),
    h('p', {}, '记一笔，或导入账单。'),
    h('div', { class: 'actions' }, h('button', { type: 'button', class: 'btn primary', onclick: actions.create }, '记一笔'), h('a', { href: '#import', class: 'btn' }, '导入账单')));
}
