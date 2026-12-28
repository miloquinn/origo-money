import { categoryGroup } from './categories.js';

const SVG = 'http://www.w3.org/2000/svg';
export const $ = (selector, root = document) => root.querySelector(selector);

// 文本一律走 textContent，流水内容不会被当成 HTML。
export function h(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props || {})) {
    if (value == null || value === false) continue;
    if (key === 'class') node.className = value;
    else if (key === 'data') Object.assign(node.dataset, value);
    else if (key === 'vars') for (const [name, v] of Object.entries(value)) node.style.setProperty(name, v);
    else if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
    else node.setAttribute(key, value === true ? '' : value);
  }
  node.append(...children.flat(Infinity).filter(c => c != null && c !== false));
  return node;
}

// 设置类列表用的彩色图标和首字头像，配色沿用分类图标。
export const tile = (name, tone = 'plain') => h('span', { class: 'cat-icon tile', data: { tone } }, icon(name));
export const avatar = (name, tone = 'clay') => h('span', { class: 'cat-icon tile avatar', data: { tone }, 'aria-hidden': 'true' }, [...(name || '记')][0].toUpperCase());

export function svg(tag, props = {}, ...children) {
  const node = document.createElementNS(SVG, tag);
  for (const [key, value] of Object.entries(props)) if (value != null && value !== false) node.setAttribute(key, value);
  node.append(...children.filter(Boolean));
  return node;
}

export function icon(name) {
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('class', 'icon');
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(SVG, 'use');
  use.setAttribute('href', `#i-${name}`);
  svg.append(use);
  return svg;
}

// 当前账本里用户自选的图标：分类名 → 图标键。
let chosenIcons = new Map();
export const chosenIcon = name => chosenIcons.get(name);
export const chosenCategories = () => [...chosenIcons.keys()];
// 返回是否有变化。
export function setChosenIcons(list) {
  const next = new Map(list.map(x => [x.name, x.icon])), same = JSON.stringify([...next]) === JSON.stringify([...chosenIcons]);
  chosenIcons = next;
  return !same;
}

// 分类图标。没有对应图标的自定义分类显示首字。
export function categoryIcon(name, chosen = chosenIcon(name)) {
  const { tone, path } = categoryGroup(name, chosen);
  if (!path) return h('span', { class: 'cat-icon', 'aria-hidden': 'true', data: { tone } }, [...name][0] || '');
  const svg = document.createElementNS(SVG, 'svg'), line = document.createElementNS(SVG, 'path');
  svg.setAttribute('viewBox', '0 0 24 24');
  line.setAttribute('d', path);
  svg.append(line);
  return h('span', { class: 'cat-icon', 'aria-hidden': 'true', data: { tone } }, svg);
}

// 重绘后把键盘焦点还给同一个控件（以 data-focus 识别）。
export function replace(root, ...children) {
  const active = root.contains(document.activeElement) ? document.activeElement.dataset.focus : null;
  root.replaceChildren(...children.flat(Infinity).filter(Boolean));
  if (active) root.querySelector(`[data-focus="${CSS.escape(active)}"]`)?.focus({ preventScroll: true });
}

let toastTimer;
export function toast(message) {
  const node = $('#toast');
  node.textContent = message;
  node.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => node.classList.remove('show'), 3600);
}

export function clearToast() { clearTimeout(toastTimer); $('#toast').classList.remove('show'); $('#toast').textContent = ''; }

export function setBusy(button, busy, label) {
  if (busy && !button.dataset.label) button.dataset.label = button.textContent;
  button.disabled = busy;
  if (busy) { button.setAttribute('aria-busy', 'true'); button.textContent = label; }
  else {
    button.removeAttribute('aria-busy');
    if (button.dataset.label) { button.textContent = button.dataset.label; delete button.dataset.label; }
  }
}
