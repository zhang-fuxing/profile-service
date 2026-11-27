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
    configResult: document.getElementById('config-result')
  };

  var state = { configFiles: [], configName: '', configWritable: false };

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
    } catch (err) {
      ui.showError(err);
      showConfigResult('err', [err.data && err.data.message ? err.data.message : err.message]);
    } finally {
      els.configValidate.disabled = false;
      els.configSave.disabled = !state.configWritable;
    }
  }

  els.configFile.addEventListener('change', function () { loadConfig(els.configFile.value); });
  els.configRefresh.addEventListener('click', loadConfigFiles);
  els.configValidate.addEventListener('click', validateConfig);
  els.configSave.addEventListener('click', saveConfig);

  ui.init();
  loadConfigFiles();
})();
