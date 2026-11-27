(function () {
  'use strict';

  var ui = window.GatewayUI;
  var esc = ui.esc;

  var els = {
    configFile: document.getElementById('config-file'),
    configRefresh: document.getElementById('config-refresh'),
    configValidate: document.getElementById('config-validate'),
    configSave: document.getElementById('config-save'),
    configPath: document.getElementById('config-path'),
    configEditor: document.getElementById('config-editor'),
    configResult: document.getElementById('config-result'),
    historySelect: document.getElementById('history-select'),
    historyView: document.getElementById('history-view'),
    historyLoad: document.getElementById('history-load'),
    historyRollback: document.getElementById('history-rollback'),
    historyMeta: document.getElementById('history-meta'),
    historyContent: document.getElementById('history-content'),
    importFormat: document.getElementById('import-format'),
    importFile: document.getElementById('import-file'),
    importSource: document.getElementById('import-source'),
    importPreview: document.getElementById('import-preview'),
    importMeta: document.getElementById('import-meta'),
    importRun: document.getElementById('import-parse'),
    importLoad: document.getElementById('import-load')
  };

  var state = { configFiles: [], configName: '', configWritable: false, history: [], importYaml: '' };

  function clearConfig() {
    state.configName = '';
    state.configWritable = false;
    els.configEditor.value = '';
    els.configEditor.disabled = true;
    els.configSave.disabled = true;
    els.configValidate.disabled = true;
    els.configPath.textContent = '';
    els.configResult.className = 'config-result';
    els.configResult.textContent = '';
    state.history = [];
    els.historySelect.innerHTML = '<option value="">暂无历史</option>';
    els.historyContent.hidden = true;
    els.historyContent.value = '';
    els.historyMeta.textContent = '保存或回滚前会自动备份当前版本，最多保留 100 份。';
    setHistoryEnabled(false);
  }

  function setHistoryEnabled(enabled) {
    els.historySelect.disabled = !enabled;
    els.historyView.disabled = !enabled;
    els.historyLoad.disabled = !enabled;
    els.historyRollback.disabled = !enabled;
  }

  function showConfigResult(kind, lines) {
    els.configResult.className = 'config-result show ' + kind;
    els.configResult.textContent = (lines || []).filter(function (line) { return line; }).join('\n');
  }

  async function loadConfig(name) {
    if (!name) {
      clearConfig();
      return;
    }
    els.configFile.disabled = true;
    try {
      var data = await ui.api('/config-files/' + encodeURIComponent(name));
      state.configName = data.name;
      state.configWritable = !!data.writable;
      els.configEditor.value = data.content || '';
      els.configEditor.disabled = false;
      els.configSave.disabled = !state.configWritable;
      els.configValidate.disabled = false;
      els.configPath.textContent = (data.path || '') + (data.writable ? ' · 可写' : ' · 只读');
      els.configResult.className = 'config-result';
      els.configResult.textContent = '';
      await loadHistory();
    } catch (err) {
      clearConfig();
      ui.showError(err);
    } finally {
      els.configFile.disabled = false;
    }
  }

  async function loadConfigFiles() {
    els.configRefresh.disabled = true;
    try {
      var data = await ui.api('/config-files');
      state.configFiles = data.files || [];
      var names = state.configFiles.map(function (f) { return f.name; });
      var name = state.configName;
      if (!name || names.indexOf(name) < 0) {
        name = names.length ? names[0] : '';
      }
      els.configFile.innerHTML = names.length
        ? state.configFiles.map(function (f) {
            return '<option value="' + esc(f.name) + '">' + esc(f.name) +
              (f.writable ? '' : '（只读）') + '</option>';
          }).join('')
        : '<option value="">未发现配置文件</option>';
      els.configFile.value = name;
      await loadConfig(name);
    } catch (err) {
      ui.showError(err);
      clearConfig();
    } finally {
      els.configRefresh.disabled = false;
    }
  }

  async function validateConfig() {
    if (!state.configName) {
      ui.toast('请先选择配置文件');
      return;
    }
    els.configValidate.disabled = true;
    els.configSave.disabled = true;
    try {
      var result = await ui.api('/config-files/' + encodeURIComponent(state.configName) + '/validate', {
        method: 'POST',
        headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
        body: els.configEditor.value
      });
      if (result.valid) {
        showConfigResult('ok', ['校验通过：' + result.endpointCount + ' 个接口',
          (result.endpointIds || []).length ? '接口 id：' + result.endpointIds.join('、') : '']);
      } else {
        showConfigResult('err', ['校验失败，共 ' + (result.errors || []).length + ' 项：']
          .concat(result.errors || []));
      }
    } catch (err) {
      ui.showError(err);
      showConfigResult('err', [err.data && err.data.message ? err.data.message : err.message]);
    } finally {
      els.configValidate.disabled = false;
      els.configSave.disabled = !state.configWritable;
    }
  }

  async function saveConfig() {
    if (!state.configName) {
      ui.toast('请先选择配置文件');
      return;
    }
    if (!state.configWritable) {
      ui.toast('该配置文件只读，不能保存');
      return;
    }
    els.configValidate.disabled = true;
    els.configSave.disabled = true;
    try {
      var result = await ui.api('/config-files/' + encodeURIComponent(state.configName) + '/validate', {
        method: 'POST',
        headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
        body: els.configEditor.value
      });
      if (!result.valid) {
        showConfigResult('err', ['校验失败，已取消保存：'].concat(result.errors || []));
        return;
      }
      var saved = await ui.api('/config-files/' + encodeURIComponent(state.configName), {
        method: 'PUT',
        headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
        body: els.configEditor.value
      });
      showConfigResult('ok', ['已保存并重载：' + saved.endpointCount + ' 个接口，耗时 ' + saved.loadMillis + ' ms']
        .concat((saved.warnings || []).map(function (w) { return '告警：' + w; })));
      ui.toast('配置已保存并重载');
      await loadHistory();
    } catch (err) {
      ui.showError(err);
      showConfigResult('err', [err.data && err.data.message ? err.data.message : err.message]);
    } finally {
      els.configValidate.disabled = false;
      els.configSave.disabled = !state.configWritable;
    }
  }

  async function loadHistory() {
    var name = state.configName;
    state.history = [];
    els.historyContent.hidden = true;
    els.historyContent.value = '';
    if (!name) {
      els.historySelect.innerHTML = '<option value="">暂无历史</option>';
      els.historyMeta.textContent = '保存或回滚前会自动备份当前版本，最多保留 100 份。';
      setHistoryEnabled(false);
      return;
    }
    try {
      var data = await ui.api('/config-files/' + encodeURIComponent(name) + '/history');
      state.history = data.history || [];
      if (!state.history.length) {
        els.historySelect.innerHTML = '<option value="">暂无历史</option>';
        els.historyMeta.textContent = '尚未产生历史版本；下一次保存或回滚会自动备份当前内容。';
        setHistoryEnabled(false);
        return;
      }
      els.historySelect.innerHTML = state.history.map(function (item) {
        return '<option value="' + esc(item.id) + '">' + esc(item.createdAt) + ' · ' + esc(item.id) + '</option>';
      }).join('');
      els.historyMeta.textContent = '共 ' + state.history.length + ' 个版本，最新在前；回滚会先备份当前版本。';
      setHistoryEnabled(true);
    } catch (err) {
      els.historySelect.innerHTML = '<option value="">读取历史失败</option>';
      setHistoryEnabled(false);
      ui.showError(err);
    }
  }

  async function fetchHistoryContent() {
    var id = els.historySelect.value;
    if (!state.configName || !id) {
      ui.toast('请先选择历史版本');
      return null;
    }
    var data = await ui.api('/config-files/' + encodeURIComponent(state.configName)
      + '/history/' + encodeURIComponent(id));
    els.historyContent.hidden = false;
    els.historyContent.value = data.content || '';
    els.historyMeta.textContent = '版本 ' + id + ' · ' + (data.createdAt || '');
    return data;
  }

  async function viewHistory() {
    try {
      await fetchHistoryContent();
    } catch (err) {
      ui.showError(err);
    }
  }

  async function loadHistoryIntoEditor() {
    try {
      var data = await fetchHistoryContent();
      if (!data) {
        return;
      }
      els.configEditor.value = data.content || '';
      els.configResult.className = 'config-result';
      els.configResult.textContent = '';
      ui.toast('历史版本已载入编辑器，保存前请先校验');
    } catch (err) {
      ui.showError(err);
    }
  }

  async function rollbackHistory() {
    var id = els.historySelect.value;
    if (!state.configName || !id) {
      ui.toast('请先选择历史版本');
      return;
    }
    if (!state.configWritable) {
      ui.toast('该配置文件只读，不能回滚');
      return;
    }
    if (!window.confirm('回滚到 ' + id + '？\n当前编辑内容会被覆盖，当前文件会先自动备份。')) {
      return;
    }
    els.historyRollback.disabled = true;
    try {
      var saved = await ui.api('/config-files/' + encodeURIComponent(state.configName)
        + '/history/' + encodeURIComponent(id) + '/rollback', { method: 'POST' });
      await loadConfig(state.configName);
      showConfigResult('ok', ['已回滚到 ' + id + ' 并重载：' + saved.endpointCount + ' 个接口，耗时 '
        + saved.loadMillis + ' ms'].concat((saved.warnings || []).map(function (w) { return '告警：' + w; })));
      ui.toast('配置已回滚并重载');
    } catch (err) {
      ui.showError(err);
      showConfigResult('err', [err.data && err.data.message ? err.data.message : err.message]);
    } finally {
      els.historyRollback.disabled = !els.historySelect.value;
    }
  }

  async function previewImport() {
    var source = els.importSource.value || '';
    if (!source.trim()) {
      ui.toast('请先粘贴或选择要导入的 JSON');
      return;
    }
    els.importRun.disabled = true;
    state.importYaml = '';
    els.importPreview.hidden = true;
    els.importPreview.value = '';
    try {
      var result = await ui.api('/import/preview?format=' + encodeURIComponent(els.importFormat.value), {
        method: 'POST',
        headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
        body: source
      });
      state.importYaml = result.yaml || '';
      els.importPreview.hidden = false;
      els.importPreview.value = state.importYaml;
      var lines = ['识别为 ' + result.format + '，生成 ' + result.endpointCount + ' 个接口'];
      (result.warnings || []).forEach(function (w) { lines.push('提示：' + w); });
      els.importMeta.textContent = lines.join(' · ');
      els.importLoad.disabled = !state.importYaml;
    } catch (err) {
      ui.showError(err);
      els.importMeta.textContent = err.data && err.data.message ? err.data.message : err.message;
      els.importLoad.disabled = true;
    } finally {
      els.importRun.disabled = false;
    }
  }

  function loadImportIntoEditor() {
    if (!state.importYaml) {
      ui.toast('请先解析预览');
      return;
    }
    if (els.configEditor.value.trim()
        && !window.confirm('载入导入结果会覆盖当前编辑器内容，继续？')) {
      return;
    }
    els.configEditor.value = state.importYaml;
    els.configResult.className = 'config-result';
    els.configResult.textContent = '';
    ui.toast('导入结果已载入编辑器，保存前请先校验');
  }

  els.configFile.addEventListener('change', function () { loadConfig(els.configFile.value); });
  els.configRefresh.addEventListener('click', loadConfigFiles);
  els.configValidate.addEventListener('click', validateConfig);
  els.configSave.addEventListener('click', saveConfig);
  els.historySelect.addEventListener('change', function () {
    els.historyContent.hidden = true;
    els.historyContent.value = '';
    setHistoryEnabled(!!els.historySelect.value);
  });
  els.historyView.addEventListener('click', viewHistory);
  els.historyLoad.addEventListener('click', loadHistoryIntoEditor);
  els.historyRollback.addEventListener('click', rollbackHistory);
  els.importRun.addEventListener('click', previewImport);
  els.importLoad.addEventListener('click', loadImportIntoEditor);
  els.importFile.addEventListener('change', function () {
    var file = els.importFile.files && els.importFile.files[0];
    if (!file) {
      return;
    }
    var reader = new FileReader();
    reader.onload = function () {
      els.importSource.value = String(reader.result || '');
      els.importMeta.textContent = '已读取 ' + file.name + '，点击“解析预览”';
    };
    reader.readAsText(file);
  });

  setHistoryEnabled(false);
  els.importLoad.disabled = true;
  ui.init();
  loadConfigFiles();
})();
