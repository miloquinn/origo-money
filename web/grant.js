import { h, icon, tile } from './dom.js';
import * as m from './model.js';

// 智能体授权范围的选择，授权页和设置弹窗共用。
const PERMS = [
  ['can_create', '新增流水'],
  ['can_categorize', '整理分类'],
  ['can_edit', '修改流水和确认到账'],
  ['can_read_notes', '读取和修改备注'],
  ['can_delete', '删除流水']
];
const HOURS = [[24, '24 小时'], [168, '7 天'], [720, '30 天'], [2160, '90 天'], [8760, '365 天']];
const PRESETS = {
  daily: { book: 'all', time: 'all', hours: 8760, perms: ['can_create', 'can_categorize', 'can_edit', 'can_read_notes'] },
  readonly: { time: 'month', hours: 720, perms: [] }
};

/** books 为 [值, 名称]，单个账本的值是它的编号。readonlyBook 是“本月只读”对应的账本。initial 排在最前并默认选中。 */
export function grantPicker({ books, readonlyBook, initial }) {
  const nowMonth = m.thisMonth();
  const cards = {
    daily: ['edit', 'clay', '日常记账', '读写全部账本和备注', '不能删除，365 天有效'],
    readonly: ['ledger', 'blue', '本月只读', `只看「${readonlyBook.name}」本月流水`, '不含备注，30 天有效'],
    custom: ['settings', 'plum', '自定义', '自选账本、时间和权限']
  };
  const order = initial === 'readonly' ? ['readonly', 'daily', 'custom'] : ['daily', 'readonly', 'custom'];
  const modes = order.map(value => {
    const [glyph, tone, title, ...lines] = cards[value];
    return h('label', { class: 'grant-mode' }, tile(glyph, tone),
      h('span', { class: 'grant-mode-text' }, h('strong', {}, title, value === 'daily' && initial === value && h('em', { class: 'grant-pick' }, '推荐')), lines.map(line => h('small', { class: 'muted' }, line))),
      h('input', { type: 'radio', name: 'mode', value, checked: value === initial, onchange: () => apply(value) }));
  });

  const row = (label, control, props) => h('label', { class: 'grant-row', ...props }, h('span', {}, label), control);
  const select = (name, options) => h('select', { name }, options.map(([value, label]) => h('option', { value }, label)));
  const pick = node => h('span', { class: 'grant-select' }, node, icon('down'));
  const book = select('book_scope', [['all', '全部账本'], ...books.map(([value, name]) => [value, `仅「${name}」`])]);
  const time = select('time_scope', [['all', '不限时间'], ['month', '指定月份'], ['year', '指定年份']]);
  const hours = select('hours', HOURS);
  const month = h('input', { type: 'month', name: 'month', value: nowMonth, placeholder: 'YYYY-MM' });
  const year = h('input', { type: 'number', name: 'year', value: nowMonth.slice(0, 4), min: 1000, max: 9999 });
  const monthRow = row('月份', month), yearRow = row('年份', year);
  const boxes = Object.fromEntries(PERMS.map(([key]) => [key, h('input', { type: 'checkbox', role: 'switch', class: 'switch', name: key })]));

  const custom = h('div', { class: 'grant-custom' },
    h('div', { class: 'grant-rows' }, row('账本', pick(book)), row('时间', pick(time)), monthRow, yearRow, row('有效期', pick(hours))),
    h('div', { class: 'grant-perms', role: 'group', 'aria-label': '允许的操作' },
      h('p', { class: 'field-hint' }, '始终可以查看所选范围的流水，还允许：'),
      h('div', { class: 'grant-rows' }, PERMS.map(([key, label]) => row(label, boxes[key]))),
      h('p', { class: 'field-hint' }, '写操作默认先预览，提交后记入安全日志。')));

  function sync() { monthRow.hidden = time.value !== 'month'; yearRow.hidden = time.value !== 'year'; }
  // 自定义从刚才选中的方案接着改。
  function apply(value) {
    custom.hidden = value !== 'custom';
    const preset = PRESETS[value];
    if (preset) {
      book.value = preset.book || String(readonlyBook.id);
      time.value = preset.time; month.value = nowMonth; hours.value = String(preset.hours);
      for (const key in boxes) boxes[key].checked = preset.perms.includes(key);
    }
    sync();
  }
  time.addEventListener('change', sync);
  // 修改流水包含整理分类，与服务端规则一致。
  boxes.can_edit.addEventListener('change', () => { if (boxes.can_edit.checked) boxes.can_categorize.checked = true; });
  boxes.can_categorize.addEventListener('change', () => { if (!boxes.can_categorize.checked) boxes.can_edit.checked = false; });
  apply(initial);

  return {
    node: h('div', { class: 'grant' }, h('div', { class: 'grant-modes', role: 'radiogroup', 'aria-label': '授权方式' }, modes), custom),
    get input() { return time.value === 'year' ? year : month; },
    check() {
      if (time.value === 'month' && !/^[1-9]\d{3}-(0[1-9]|1[0-2])$/.test(month.value.trim())) return '请填写有效月份（YYYY-MM）。';
      if (time.value === 'year' && !/^[1-9]\d{3}$/.test(year.value.trim())) return '请填写四位年份。';
      return '';
    },
    read() {
      const all_books = book.value === 'all';
      return {
        book_id: all_books ? 0 : Number(book.value), all_books,
        month: time.value === 'all' ? 'all' : (time.value === 'year' ? year : month).value.trim(),
        hours: Number(hours.value),
        ...Object.fromEntries(PERMS.map(([key]) => [key, boxes[key].checked]))
      };
    }
  };
}
