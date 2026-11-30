(function () {
  'use strict';

  var API_BASE = document.body.getAttribute('data-admin-path') || window.GATEWAY_BASE || '';
  var TOKEN_KEY = 'gateway.adminToken';

  function esc(value) {
    return String(value == null ? '' : value)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  function token() {
    var input = document.getElementById('token');
    return input ? input.value.trim() : '';
  }

  function headers(extra) {
    var result = Object.assign({}, extra || {});
    var value = token();
    if (value) result['X-Admin-Token'] = value;
    return result;
  }

  async function api(path, options) {
    options = options || {};
    var init = {
      method: options.method || 'GET',
      headers: headers(options.headers),
      cache: 'no-store',
      credentials: 'same-origin'
    };
    if (options.body !== undefined) init.body = options.body;
    var response = await fetch(API_BASE + path, init);
    var text = await response.text();
    var data = null;
    if (text) {
      try { data = JSON.parse(text); } catch (e) { data = text; }
    }
    if (!response.ok) {
      var error = new Error('HTTP ' + response.status);
      error.status = response.status;
      error.data = data;
      throw error;
    }
    return data;
  }

  function showError(err) {
    var banner = document.getElementById('banner');
    if (!banner) return;
    if (!err) {
      banner.classList.remove('show');
      banner.textContent = '';
      return;
    }
    var data = err.data || {};
    var text = '请求失败（HTTP ' + (err.status || '?') + '）';
    if (data.code) text += ' · ' + data.code;
    if (data.message) text += '\n' + data.message;
    if (err.status === 401) {
      text += '\n登录会话可能已过期，请刷新页面重新登录，或在右上角填写管理令牌（X-Admin-Token）。';
    }
    banner.textContent = text;
    banner.classList.add('show');
  }

  function showMessage(text) {
    var banner = document.getElementById('banner');
    if (!banner) return;
    banner.textContent = text;
    banner.classList.add('show');
  }

  var toastTimer = null;

  function toast(message) {
    var el = document.getElementById('toast');
    if (!el) return;
    el.textContent = message;
    el.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { el.classList.remove('show'); }, 2600);
  }

  /**
   * 复制文本到剪贴板，返回 Promise。
   *
   * navigator.clipboard 只在安全上下文（https / localhost）才有，内网 http + IP 部署时是 undefined，
   * 所以必须保留 document.execCommand('copy') 兜底，否则 Linux 上用 http 访问管理台会「点了没反应」。
   * 两条路径都失败时 reject，由调用方提示用户手动复制。
   */
  function copyText(text) {
    var value = String(text == null ? '' : text);
    return new Promise(function (resolve, reject) {
      if (navigator.clipboard && window.isSecureContext) {
        navigator.clipboard.writeText(value).then(resolve, function () {
          if (legacyCopy(value)) {
            resolve();
          } else {
            reject(new Error('copy-failed'));
          }
        });
        return;
      }
      if (legacyCopy(value)) {
        resolve();
      } else {
        reject(new Error('copy-failed'));
      }
    });
  }

  /** 兼容非安全上下文的复制：借一个不可见的只读 textarea 选中后执行 copy 命令。 */
  function legacyCopy(value) {
    var area = document.createElement('textarea');
    area.value = value;
    area.setAttribute('readonly', 'readonly');
    area.style.position = 'fixed';
    area.style.top = '0';
    area.style.left = '-9999px';
    area.style.opacity = '0';
    document.body.appendChild(area);
    var copied = false;
    try {
      area.focus();
      area.select();
      area.setSelectionRange(0, value.length);
      copied = document.execCommand('copy');
    } catch (ignored) {
      copied = false;
    } finally {
      document.body.removeChild(area);
    }
    return copied;
  }

  async function health() {
    var pill = document.getElementById('health');
    var label = document.getElementById('health-text');
    if (!pill || !label) return;
    try {
      var data = await api('/health');
      pill.classList.remove('down');
      label.textContent = 'UP · ' + data.endpointCount + ' 接口 · 运行 ' + data.uptimeSeconds + 's';
    } catch (err) {
      pill.classList.add('down');
      label.textContent = 'DOWN';
    }
  }

  async function logout() {
    try {
      await fetch(API_BASE + '/session', {
        method: 'DELETE',
        credentials: 'same-origin',
        cache: 'no-store'
      });
    } catch (ignored) {
      /* 即使请求失败也清掉本地令牌并刷新 */
    }
    sessionStorage.removeItem(TOKEN_KEY);
    location.reload();
  }

  function init() {
    var input = document.getElementById('token');
    if (input) {
      input.value = sessionStorage.getItem(TOKEN_KEY) || '';
      input.addEventListener('change', function () {
        sessionStorage.setItem(TOKEN_KEY, input.value.trim());
        location.reload();
      });
    }
    var logoutButton = document.getElementById('logout');
    if (logoutButton) logoutButton.addEventListener('click', logout);
    health();
  }

  window.GatewayUI = {
    base: API_BASE,
    esc: esc,
    api: api,
    headers: headers,
    toast: toast,
    copy: copyText,
    showError: showError,
    showMessage: showMessage,
    health: health,
    logout: logout,
    init: init
  };
})();
