(function () {
  'use strict';

  var ui = window.GatewayUI;
  var esc = ui.esc;

  var els = {
    reqSearch: document.getElementById('req-search'),
    reqRows: document.getElementById('req-rows'),
    reqRefresh: document.getElementById('req-refresh'),
    reqClear: document.getElementById('req-clear'),
    reqCopy: document.getElementById('req-copy'),
    reqReplay: document.getElementById('req-replay'),
    reqReplayResult: document.getElementById('req-replay-result'),
    reqCount: document.getElementById('req-count'),
    reqConfig: document.getElementById('req-config'),
    reqDetail: document.getElementById('req-detail')
  };

  var state = { requests: [], reqFilter: '', yaml: '', selectedId: '' };

  function methodBadges(methods) {
    var list = methods && methods.length ? methods : ['*'];
    return list.map(function (m) { return '<span class="method ' + esc(m) + '">' + esc(m) + '</span>'; }).join(' ');
  }

  function renderRequests() {
    els.reqRows.innerHTML = state.requests.map(function (r) {
      var time = String(r.at || '').replace('T', ' ').replace(/\..*$/, '').slice(11);
      return '<tr class="item" data-req="' + esc(r.id) + '">' +
        '<td class="muted">' + esc(time) + '</td>' +
        '<td>' + methodBadges([r.method]) + '</td>' +
        '<td class="path">' + esc(r.path) + (r.query ? '?<span class="muted">' + esc(r.query) + '</span>' : '') + '</td>' +
        '<td>' + esc(r.status) + '</td>' +
        '<td>' + esc(r.durationMs) + ' ms</td>' +
        '<td class="mono">' + esc(r.endpointId || '-') + '</td>' +
        '<td class="muted">' + esc((r.responsePreview || '').slice(0, 60)) + '</td></tr>';
    }).join('');
  }

  async function loadRequests() {
    try {
      var query = '?limit=30' + (state.reqFilter ? '&q=' + encodeURIComponent(state.reqFilter) : '');
      var data = await ui.api('/requests' + query);
      state.requests = data.items || [];
      els.reqCount.textContent = '共 ' + data.total + ' 条，显示 ' + state.requests.length + ' 条';
      renderRequests();
      loadRecordingInfo();
    } catch (err) {
      ui.showError(err);
    }
  }

  async function showRequest(id) {
    try {
      var d = await ui.api('/requests/' + id);
      state.yaml = d.yaml || '';
      var headerLines = Object.keys(d.requestHeaders || {}).map(function (key) {
        return '  ' + key + ': ' + d.requestHeaders[key];
      }).join('\n');
      els.reqDetail.textContent =
        d.method + ' ' + d.path + (d.query ? '?' + d.query : '') + '\n' +
        'traceId: ' + d.traceId + '\n' +
        '命中接口: ' + (d.endpointId || '-') + '\n' +
        '耗时: ' + d.durationMs + 'ms\n\n' +
        '请求头:\n' + (headerLines || '  (无)') + '\n\n' +
        '请求体:\n' + (d.requestBody || '(空)') + '\n\n' +
        '响应 (' + d.status + ', ' + (d.responseContentType || '-') + '):\n' + (d.responseBody || '(空)') +
        '\n\n---- 回放配置 ----\n' + state.yaml;
      els.reqDetail.classList.add('show');
      els.reqCopy.hidden = false;
      els.reqReplay.disabled = false;
      state.selectedId = String(id);
      els.reqReplayResult.className = 'config-result';
      els.reqReplayResult.textContent = '';
    } catch (err) {
      ui.showError(err);
    }
  }

  async function loadRecordingInfo() {
    try {
      var d = await ui.api('/recording');
      var capture = d.fullCapture
        ? '完整录制'
        : (d.effectiveMaxBodyChars > 0 ? 'body 截断 ' + d.effectiveMaxBodyChars + ' 字符' : '完整录制');
      var persist = d.persistEnabled
        ? '落盘 ' + d.persistDir + '（已写 ' + d.archivedCount + ' 条）'
        : '不落盘';
      els.reqConfig.textContent = capture + ' · ' + persist;
    } catch (err) {
      els.reqConfig.textContent = '';
    }
  }

  async function clearRequests() {
    try {
      await ui.api('/requests', { method: 'DELETE' });
      state.requests = [];
      els.reqDetail.classList.remove('show');
      els.reqCopy.hidden = true;
      els.reqReplay.disabled = true;
      state.selectedId = '';
      els.reqReplayResult.className = 'config-result';
      els.reqReplayResult.textContent = '';
      await loadRequests();
      ui.toast('请求记录已清空');
    } catch (err) {
      ui.showError(err);
    }
  }

  async function replayRequest() {
    if (!state.selectedId) {
      ui.toast('请先选择一条请求');
      return;
    }
    els.reqReplay.disabled = true;
    try {
      var result = await ui.api('/requests/' + encodeURIComponent(state.selectedId) + '/replay', {
        method: 'POST'
      });
      var lines = ['重放' + (result.ok ? '通过' : '失败') + '：' + (result.message || ''),
        '原始状态 ' + result.recordedStatus + ' → 实际 ' + result.status
          + '，耗时 ' + result.durationMs + ' ms，Content-Type: ' + (result.contentType || '-')];
      (result.assertions || []).forEach(function (a) {
        lines.push((a.passed ? 'PASS ' : 'FAIL ') + a.name + ' · 期望 ' + a.expected + ' · 实际 ' + a.actual);
      });
      if (result.body) {
        lines.push('响应体：' + String(result.body).slice(0, 500));
      }
      els.reqReplayResult.className = 'config-result show ' + (result.ok ? 'ok' : 'err');
      els.reqReplayResult.textContent = lines.join('\n');
      ui.toast(result.ok ? '重放通过' : '重放未通过');
    } catch (err) {
      ui.showError(err);
      els.reqReplayResult.className = 'config-result show err';
      els.reqReplayResult.textContent = err.data && err.data.message ? err.data.message : err.message;
    } finally {
      els.reqReplay.disabled = !state.selectedId;
    }
  }

  els.reqRefresh.addEventListener('click', loadRequests);
  els.reqClear.addEventListener('click', clearRequests);
  els.reqReplay.addEventListener('click', replayRequest);
  els.reqSearch.addEventListener('input', function () {
    state.reqFilter = els.reqSearch.value.trim();
    loadRequests();
  });
  els.reqRows.addEventListener('click', function (event) {
    var row = event.target.closest('tr.item');
    if (row) showRequest(row.getAttribute('data-req'));
  });
  els.reqCopy.addEventListener('click', function () {
    if (!state.yaml) return;
    ui.copy(state.yaml).then(function () {
      ui.toast('回放配置已复制到剪贴板');
    }).catch(function () {
      ui.showMessage('浏览器不允许访问剪贴板，请手动选中复制回放配置');
    });
  });

  ui.init();
  loadRequests();
})();
