(function () {
  'use strict';

  var ui = window.GatewayUI;
  var esc = ui.esc;

  var els = {
    rows: document.getElementById('rows'),
    empty: document.getElementById('empty'),
    search: document.getElementById('search'),
    sourceFilter: document.getElementById('source-filter'),
    refresh: document.getElementById('refresh'),
    reload: document.getElementById('reload'),
    openapi: document.getElementById('openapi'),
    statEndpoints: document.getElementById('stat-endpoints'),
    statRoutes: document.getElementById('stat-routes'),
    statCost: document.getElementById('stat-cost'),
    statLoaded: document.getElementById('stat-loaded'),
    statSources: document.getElementById('stat-sources'),
    faultRate: document.getElementById('fault-rate'),
    faultDelay: document.getElementById('fault-delay'),
    faultApply: document.getElementById('fault-apply'),
    faultReset: document.getElementById('fault-reset'),
    stateClear: document.getElementById('state-clear')
  };

  var state = { endpoints: [], filter: '', sourceFilter: '', expanded: {} };

  function methodBadges(methods) {
    var list = methods && methods.length ? methods : ['*'];
    return list.map(function (m) { return '<span class="method ' + esc(m) + '">' + esc(m) + '</span>'; }).join(' ');
  }

  function matches(endpoint) {
    if (state.sourceFilter && endpoint.sourceFile !== state.sourceFilter) return false;
    if (!state.filter) return true;
    var haystack = [endpoint.id, endpoint.path, endpoint.description,
      (endpoint.tags || []).join(' '), endpoint.responseType,
      (endpoint.methods || []).join(' '), endpoint.sourceFile].join(' ').toLowerCase();
    return haystack.indexOf(state.filter) !== -1;
  }

  function paramTable(params) {
    if (!params || !params.length) return '<div class="muted">无入参声明</div>';
    return '<table><thead><tr><th>名称</th><th>位置</th><th>类型</th><th>必填</th></tr></thead><tbody>' +
      params.map(function (p) {
        return '<tr><td class="mono">' + esc(p.name) + '</td><td>' + esc(p.in) + '</td><td>' +
          esc(p.type) + '</td><td>' + (p.required ? '是' : '否') + '</td></tr>';
      }).join('') + '</tbody></table>';
  }

  function scenarioList(scenarios) {
    if (!scenarios || !scenarios.length) return '<div class="muted">无场景配置</div>';
    return '<div>' + scenarios.map(function (name) {
      return '<span class="tag">' + esc(name || '未命名') + '</span>';
    }).join('') + '</div>';
  }

  function rowHtml(endpoint, index) {
    var detailId = 'detail-' + index;
    var row = '<tr class="item" data-index="' + index + '">' +
      '<td>' + methodBadges(endpoint.methods) + '</td>' +
      '<td class="path">' + esc(endpoint.path) + '</td>' +
      '<td class="mono">' + esc(endpoint.id) + '</td>' +
      '<td class="mono">' + (endpoint.sourceFile ? esc(endpoint.sourceFile) : '<span class="muted">-</span>') + '</td>' +
      '<td>' + esc(endpoint.responseType) + '</td>' +
      '<td>' + (endpoint.params ? endpoint.params.length : 0) + '</td>' +
      '<td>' + (endpoint.scenarios ? endpoint.scenarios.length : 0) + '</td>' +
      '<td>' + (endpoint.description ? esc(endpoint.description) : '<span class="muted">-</span>') +
      ((endpoint.tags && endpoint.tags.length)
        ? '<div>' + endpoint.tags.map(function (t) { return '<span class="tag">' + esc(t) + '</span>'; }).join('') + '</div>'
        : '') +
      '</td>' +
      '<td class="actions">' +
      '<button data-toggle="' + esc(endpoint.id) + '" data-enabled="' + (endpoint.runtimeEnabled === false) + '">' +
      (endpoint.runtimeEnabled === false ? '启用' : '停用') + '</button>' +
      '<button data-copy="' + esc(endpoint.path) + '">复制路径</button></td>' +
      '</tr>';
    if (state.expanded[index]) {
      row += '<tr class="detail" id="' + detailId + '"><td colspan="9"><div class="detail-inner">' +
        '<div><h4>入参</h4>' + paramTable(endpoint.params) + '</div>' +
        '<div><h4>场景</h4>' + scenarioList(endpoint.scenarios) +
        '<h4 style="margin-top:12px">其他</h4><div class="hint">响应类型：' + esc(endpoint.responseType) +
        ' · 延迟：' + esc(endpoint.delayMs || 0) + 'ms · 启用：' + (endpoint.enabled === false ? '否' : '是') + '</div></div>' +
        '</div></td></tr>';
    }
    return row;
  }

  function renderSourceOptions() {
    var sources = [];
    state.endpoints.forEach(function (endpoint) {
      if (endpoint.sourceFile && sources.indexOf(endpoint.sourceFile) < 0) {
        sources.push(endpoint.sourceFile);
      }
    });
    sources.sort();
    els.sourceFilter.innerHTML = '<option value="">全部来源</option>' + sources.map(function (source) {
      return '<option value="' + esc(source) + '">' + esc(source) + '</option>';
    }).join('');
    if (state.sourceFilter && sources.indexOf(state.sourceFilter) < 0) {
      state.sourceFilter = '';
    }
    els.sourceFilter.value = state.sourceFilter;
  }

  function render() {
    var visible = state.endpoints.filter(matches);
    els.rows.innerHTML = visible.map(function (e) {
      return rowHtml(e, state.endpoints.indexOf(e));
    }).join('');
    els.empty.hidden = visible.length !== 0;
  }

  function applyMeta(meta) {
    els.statEndpoints.textContent = meta.endpointCount == null ? '-' : meta.endpointCount;
    els.statRoutes.textContent = meta.routeCount == null ? '-' : meta.routeCount;
    els.statCost.textContent = meta.loadMillis == null ? '-' : meta.loadMillis + ' ms';
    els.statLoaded.textContent = meta.loadedAt || '-';
    els.statSources.textContent = (meta.sources && meta.sources.length) ? meta.sources.join('、') : '-';
  }

  async function load() {
    els.refresh.disabled = true;
    try {
      var data = await ui.api('/endpoints');
      state.endpoints = data.endpoints || [];
      applyMeta(data);
      renderSourceOptions();
      if (data.warnings && data.warnings.length) {
        ui.showMessage('配置加载告警：\n' + data.warnings.join('\n'));
      } else {
        ui.showError(null);
      }
      render();
    } catch (err) {
      ui.showError(err);
      if (err.status === 401) {
        state.endpoints = [];
        renderSourceOptions();
        render();
      }
    } finally {
      els.refresh.disabled = false;
    }
  }

  async function reload() {
    els.reload.disabled = true;
    try {
      var data = await ui.api('/reload', { method: 'POST' });
      ui.toast('配置已重载：' + data.endpointCount + ' 个接口，耗时 ' + data.costMillis + ' ms');
      ui.showError(null);
      await load();
    } catch (err) {
      ui.showError(err);
      ui.toast('重载失败，继续使用旧配置');
    } finally {
      els.reload.disabled = false;
    }
  }

  async function openApi() {
    try {
      var response = await fetch(ui.base + '/openapi.json', { headers: ui.headers(), cache: 'no-store' });
      var text = await response.text();
      if (!response.ok) {
        var data = null;
        try { data = JSON.parse(text); } catch (e) { /* ignore */ }
        var error = new Error('HTTP ' + response.status);
        error.status = response.status;
        error.data = data;
        throw error;
      }
      var blob = new Blob([text], { type: 'application/json' });
      window.open(URL.createObjectURL(blob), '_blank');
    } catch (err) {
      ui.showError(err);
    }
  }

  async function loadFault() {
    try {
      var data = await ui.api('/fault');
      els.faultRate.value = data.errorRate;
      els.faultDelay.value = data.delayMs;
    } catch (err) {
      /* 令牌未填时不打扰用户 */
    }
  }

  async function applyFault(reset) {
    try {
      var query = reset
        ? '?reset=true'
        : '?error-rate=' + encodeURIComponent(els.faultRate.value || '0')
          + '&delay-ms=' + encodeURIComponent(els.faultDelay.value || '0');
      var data = await ui.api('/fault' + query, { method: 'POST' });
      els.faultRate.value = data.errorRate;
      els.faultDelay.value = data.delayMs;
      ui.showError(null);
      ui.toast('故障注入：错误率 ' + data.errorRate + '，延迟 ' + data.delayMs + 'ms');
    } catch (err) {
      ui.showError(err);
    }
  }

  async function toggleEndpoint(id, enabled) {
    try {
      await ui.api('/endpoints/' + encodeURIComponent(id) + '/enabled?enabled=' + enabled, { method: 'POST' });
      ui.toast((enabled ? '已启用：' : '已停用：') + id);
      await load();
    } catch (err) {
      ui.showError(err);
    }
  }

  async function clearState() {
    if (!window.confirm('清空所有有状态 CRUD 的内存数据？')) {
      return;
    }
    try {
      await ui.api('/state', { method: 'DELETE' });
      ui.toast('内存数据已清空');
    } catch (err) {
      ui.showError(err);
    }
  }

  els.rows.addEventListener('click', function (event) {
    var toggle = event.target.closest('[data-toggle]');
    if (toggle) {
      event.stopPropagation();
      toggleEndpoint(toggle.getAttribute('data-toggle'), toggle.getAttribute('data-enabled') === 'true');
      return;
    }
    var copy = event.target.closest('[data-copy]');
    if (copy) {
      event.stopPropagation();
      var text = location.origin + copy.getAttribute('data-copy');
      ui.copy(text).then(function () {
        ui.toast('已复制：' + text);
      }).catch(function () {
        ui.showMessage('浏览器不允许访问剪贴板，请手动选中复制：' + text);
      });
      return;
    }
    var row = event.target.closest('tr.item');
    if (!row) return;
    var index = Number(row.getAttribute('data-index'));
    state.expanded[index] = !state.expanded[index];
    render();
  });

  els.search.addEventListener('input', function () {
    state.filter = els.search.value.trim().toLowerCase();
    render();
  });
  els.sourceFilter.addEventListener('change', function () {
    state.sourceFilter = els.sourceFilter.value;
    render();
  });
  els.refresh.addEventListener('click', load);
  els.reload.addEventListener('click', reload);
  els.openapi.addEventListener('click', openApi);
  els.faultApply.addEventListener('click', function () { applyFault(false); });
  els.faultReset.addEventListener('click', function () { applyFault(true); });
  els.stateClear.addEventListener('click', clearState);

  ui.init();
  load();
  loadFault();
})();
