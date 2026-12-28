// 纯计算。金额全程用整数分，时间按北京时间字符串处理，不经过本机时区。
export const KINDS = { expense: '支出', income: '收入', refund: '退款', sales_return: '销售退款', transfer: '转账' };
export const SOURCES = { manual: '手动', xiaobu: '账单导入', shortcut: '快捷指令', reconcile: '对账补录', agent: '智能体' };

export const deviceOf = e => (typeof e?.device === 'string' && e.device.trim()) || '未知设备';
export const originOf = e => `${deviceOf(e)} · ${SOURCES[e.source] || '未知渠道'}`;

// 待核对只是备注开头的固定标记，标为已核对时仅去掉它。
const PENDING = '【待核对】';
export const isDue = e => e?.kind === 'transfer' && e.note?.startsWith('【待收款】');
export const isPending = note => Boolean(note?.startsWith(PENDING));
export const dropPending = note => (isPending(note) ? note.slice(PENDING.length) : note);

const pad = n => String(n).padStart(2, '0');
const beijing = new Intl.DateTimeFormat('en-US', {
  timeZone: 'Asia/Shanghai', hourCycle: 'h23', year: 'numeric', month: '2-digit',
  day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit'
});

export function now(date = new Date()) {
  const p = Object.fromEntries(beijing.formatToParts(date).map(x => [x.type, x.value]));
  return `${p.year}-${p.month}-${p.day}T${p.hour}:${p.minute}:${p.second}`;
}
// 接口里的账号时间是 Unix 秒。
export const stamp = seconds => now(new Date(seconds * 1000)).replace('T', ' ').slice(0, 16);
export const today = () => now().slice(0, 10);
export const thisMonth = () => now().slice(0, 7);
export const monthOf = e => e.time.slice(0, 7);
export const dayOf = e => e.time.slice(0, 10);

export function shiftMonth(month, delta) {
  const [y, m] = month.split('-').map(Number);
  const total = y * 12 + m - 1 + delta;
  return `${Math.floor(total / 12)}-${pad(total % 12 + 1)}`;
}
export function monthLabel(month) {
  const [y, m] = month.split('-').map(Number);
  return `${y}年${m}月`;
}
export function monthDays(month) {
  const [y, m] = month.split('-').map(Number);
  return {
    count: new Date(Date.UTC(y, m, 0)).getUTCDate(),
    offset: (new Date(Date.UTC(y, m - 1, 1)).getUTCDay() + 6) % 7 // 周一起
  };
}
export function dayLabel(day, withYear = false) {
  const [y, m, d] = day.split('-').map(Number);
  const week = '日一二三四五六'[new Date(Date.UTC(y, m - 1, d)).getUTCDay()];
  return `${withYear ? `${y}年` : ''}${m}月${d}日 周${week}`;
}

export function money(cents, symbol = true) {
  const abs = Math.abs(cents);
  const yuan = String(Math.floor(abs / 100)).replace(/\B(?=(\d{3})+$)/g, ',');
  return `${cents < 0 ? '−' : ''}${symbol ? '¥' : ''}${yuan}.${pad(abs % 100)}`;
}
export function shortMoney(cents) {
  const yuan = Math.abs(cents) / 100;
  const sign = cents < 0 ? '−' : '';
  if (yuan > 0 && yuan < 1) return `${sign}<1`;
  if (Math.round(yuan) < 10000) return sign + Math.round(yuan);
  return `${sign}${(yuan / 10000).toFixed(yuan < 1e6 ? 1 : 0).replace(/\.0$/, '')}万`;
}
export function signedMoney(entry) {
  const sign = { expense: '−', income: '+', refund: '+', sales_return: '−', transfer: '' }[entry.kind];
  return sign + money(entry.cents);
}

// 返回分，无效返回 null。不经过浮点。
export function parseAmount(text) {
  const clean = text.normalize('NFKC').trim().replace(/^¥\s*/, '').replace('。', '.');
  if (clean.includes(',') && !/^\d{1,3}(,\d{3})+(\.\d{1,2})?$/.test(clean)) return null;
  const match = /^(\d{0,10})(?:\.(\d{0,2}))?$/.exec(clean.replaceAll(',', ''));
  if (!match || !(match[1] || match[2])) return null;
  const cents = Number(match[1] || 0) * 100 + Number((match[2] || '').padEnd(2, '0'));
  return cents > 0 && cents <= 999999999999 ? cents : null;
}
export const amountInput = cents => `${Math.floor(cents / 100)}.${pad(cents % 100)}`;

export function summarize(entries) {
  const s = { expense: 0, income: 0, refund: 0, sales_return: 0, receivable: 0, transfer: 0 };
  for (const e of entries) s[isDue(e) ? 'receivable' : e.kind] += e.cents;
  s.income -= s.sales_return;
  return { ...s, net: s.expense - s.refund, balance: s.income - s.expense + s.refund, count: entries.length };
}
export function groupBy(entries, key) {
  const map = new Map();
  for (const e of entries) {
    const k = key(e);
    if (map.has(k)) map.get(k).push(e); else map.set(k, [e]);
  }
  return map;
}
export function categories(entries) {
  const spend = entries.filter(e => e.kind === 'expense' || e.kind === 'refund');
  return [...groupBy(spend, e => e.category)]
    .map(([name, list]) => ({ name, net: summarize(list).net, count: list.length }))
    .sort((a, b) => b.net - a.net || a.name.localeCompare(b.name, 'zh-CN'));
}
// 当月只和上月同期比，避免月中拿半个月去比整月。
export function comparison(entries, month) {
  const previous = shiftMonth(month, -1);
  const current = month === thisMonth();
  const limit = current ? today().slice(8) : '99';
  const base = entries.filter(e => monthOf(e) === previous && e.time.slice(8, 10) <= limit);
  if (!base.length) return null;
  const mine = entries.filter(e => monthOf(e) === month && e.time.slice(8, 10) <= limit);
  return { diff: summarize(mine).net - summarize(base).net, label: current ? '上月同期' : '上月' };
}
export const newestFirst = (a, b) => (a.time < b.time ? 1 : a.time > b.time ? -1 : b.id - a.id);

export function matches(entry, query) {
  const words = query.normalize('NFKC').toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) return true;
  const text = [entry.merchant, entry.category, entry.note || '', KINDS[entry.kind], originOf(entry),
    amountInput(entry.cents), money(entry.cents)].join('\n').normalize('NFKC').toLowerCase();
  return words.every(word => text.includes(word));
}
export function scale(values) {
  const max = Math.max(0, ...values), min = Math.min(0, ...values);
  if (max === min) return null;
  const raw = (max - min) / 3;
  const unit = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 2.5, 5, 10].find(n => n * unit >= raw) * unit;
  const low = Math.floor(min / step), high = Math.ceil(max / step);
  return { min: low * step, max: high * step, ticks: Array.from({ length: high - low + 1 }, (_, i) => (low + i) * step) };
}
