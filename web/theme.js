// 首屏前执行，避免深浅闪烁。普通脚本，非 module。
(function () {
  var KEY = 'money.theme';
  var media = window.matchMedia('(prefers-color-scheme: dark)');
  function read() {
    try { return localStorage.getItem(KEY) || 'system'; } catch (e) { return 'system'; }
  }
  var choice = read();
  function apply() {
    var dark = choice === 'dark' || (choice === 'system' && media.matches);
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
    var meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.content = dark ? '#262624' : '#faf9f5';
  }
  window.moneyTheme = {
    get: function () { return choice; },
    set: function (next) {
      choice = next;
      try { localStorage.setItem(KEY, next); } catch (e) { /* 隐私模式下只在本次生效 */ }
      apply();
    }
  };
  media.addEventListener('change', apply);
  apply();
})();
