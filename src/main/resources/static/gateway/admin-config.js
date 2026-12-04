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
    configGutter: document.getElementById('config-gutter'),
    configIndentStatus: document.getElementById('config-indent-status'),
    configResult: document.getElementById('config-result'),
    configTemplate: document.getElementById('config-template'),
    configTemplateInsert: document.getElementById('config-template-insert'),
    configTabFix: document.getElementById('config-tab-fix'),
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

  // 编辑器增强：行号、缩进辅助、缩进体检都在 admin-yaml-editor.js 里，这里只接线
  var editor = window.GatewayYamlEditor.attach(els.configEditor, {
    gutter: els.configGutter,
    status: els.configIndentStatus,
    indent: 2,
    onSave: function () { saveConfig(); },
    onNotice: function (text) { ui.toast(text); }
  });

  function clearConfig() {
    state.configName = '';
    state.configWritable = false;
    els.configEditor.value = '';
    editor.refresh();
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

  function showConfigResult(kind, lines, issues) {
    els.configResult.className = 'config-result show ' + kind;
    els.configResult.textContent = (lines || []).filter(function (line) { return line; }).join('\n');
    if (!issues || !issues.length) {
      return;
    }
    // 带行号的问题渲染成可点击按钮，点一下直接把光标跳到出错行
    var list = document.createElement('div');
    list.className = 'config-issue-list';
    issues.forEach(function (issue) {
      var button = document.createElement('button');
      button.type = 'button';
      button.className = 'config-issue';
      var label = issue.line > 0 ? '第 ' + issue.line + ' 行' : '定位不到行号';
      button.textContent = label + ' · ' + issue.hint;
      if (issue.snippet) {
        var code = document.createElement('code');
        code.textContent = issue.snippet;
        button.appendChild(code);
      }
      button.addEventListener('click', function () {
        if (issue.line > 0) {
          editor.reveal(issue.line);
        }
      });
      list.appendChild(button);
    });
    els.configResult.appendChild(list);
  }

  /** 校验失败时把光标送到第一处会报错的位置，省去肉眼找行。 */
  function focusFirstIssue(issues) {
    if (!issues || !issues.length) {
      return;
    }
    var first = issues.filter(function (item) { return item.line > 0; })[0];
    if (first) {
      editor.reveal(first.line);
    }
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
      editor.refresh();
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
          .concat(result.errors || []), result.issues);
        focusFirstIssue(result.issues);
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
        showConfigResult('err', ['校验失败，已取消保存：'].concat(result.errors || []), result.issues);
        focusFirstIssue(result.issues);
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
      editor.refresh();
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
    editor.refresh();
    els.configResult.className = 'config-result';
    els.configResult.textContent = '';
    ui.toast('导入结果已载入编辑器，保存前请先校验');
  }

  /**
   * 常用片段模板。字段名与 example.yml 保持一致，插入后只需改 id / path；
   * 首行带 2 空格缩进，因为模板都插在 endpoints 列表里。
   */
  var TEMPLATES = {
    json: [
      '  - id: demo-json',
      '    path: /api/v1/demo',
      '    methods: [GET]',
      '    produces: [application/json]',
      '    description: 示例接口',
      '    tags: [demo]',
      '    request:',
      '      params:',
      '        - name: id',
      '          in: QUERY',
      '          required: true',
      '          type: STRING',
      '    response:',
      '      status: 200',
      '      type: json',
      '      json:',
      '        code: 0',
      '        message: ok',
      '        id: "${query.id}"'
    ].join('\n'),
    soap: [
      '  - id: demo-soap',
      '    path: /api/v1/demo/InterfaceBus.asmx',
      '    methods: [POST]',
      '    description: SOAP 信封入参，按元素名取值后返回 JSON',
      '    tags: [soap]',
      '    consumes: [text/xml, application/soap+xml]',
      '    produces: [application/json, text/xml]',
      '    request:',
      '      body-required: true',
      '      params:',
      '        - name: InterfaceCode',
      '          in: XML',
      '          required: true',
      '          status: 401',
      '          message: 缺失目标接口代码',
      '        - name: AccessAccount',
      '          in: XML',
      '        - name: Paramters',
      '          in: XML',
      '    response:',
      '      status: 200',
      '      type: json',
      '      json:',
      '        Status: 1',
      "        Error: ''",
      '        Data:',
      '          function: "${params.InterfaceCode}"',
      '          username: "${params.AccessAccount}"',
      '          param: "${params.Paramters}"'
    ].join('\n'),
    proxy: [
      '  - id: demo-proxy',
      '    path: /api/v1/demo/proxy/**',
      '    methods: [GET, POST]',
      '    description: 透传到上游，base-url 可由请求头指定',
      '    tags: [proxy]',
      '    response:',
      '      type: proxy',
      '      proxy:',
      '        base-url: "${header.X-Upstream}"',
      '        timeout-ms: 3000',
      '        forward-headers: [X-Request-Id]'
    ].join('\n'),
    directory: [
      '  - id: demo-files',
      '    path: /api/v1/demo-files/**',
      '    methods: [GET, POST]',
      '    description: 目录共享，支持列表、下载、上传与新建目录',
      '    tags: [share]',
      '    response:',
      '      type: directory',
      '      directory:',
      '        path: ./shared',
      '        listing: true',
      '        download: true',
      '        upload: true',
      '        mkdir: true',
      '        max-upload-bytes: 10485760'
    ].join('\n')
  };

  /** 在光标处插入模板；用 setRangeText 保留撤销栈，插入后立即体检。 */
  function insertTemplate() {
    var snippet = TEMPLATES[els.configTemplate.value];
    if (!snippet) {
      return;
    }
    var textarea = els.configEditor;
    var position = textarea.selectionStart;
    var lineStart = textarea.value.lastIndexOf('\n', position - 1) + 1;
    var atLineStart = textarea.value.slice(lineStart, position).trim() === '';
    var prefix = atLineStart ? '' : '\n';
    textarea.setRangeText(prefix + snippet + '\n', position, textarea.selectionEnd, 'end');
    editor.refresh();
    editor.focus();
    ui.toast('已插入片段，请改掉 id 与 path 后再校验保存');
  }

  /** 把行首缩进里的 Tab 批量换成空格，直接赋值后可 Ctrl+Z 前先确认。 */
  function fixIndentTabs() {
    var changed = editor.convertIndentTabs();
    if (!changed) {
      ui.toast('没有发现缩进里的 Tab');
      return;
    }
    ui.toast('已把 ' + changed + ' 行的 Tab 缩进换成 2 个空格');
  }

  els.configFile.addEventListener('change', function () { loadConfig(els.configFile.value); });
  els.configRefresh.addEventListener('click', loadConfigFiles);
  els.configValidate.addEventListener('click', validateConfig);
  els.configSave.addEventListener('click', saveConfig);
  els.configTemplateInsert.addEventListener('click', insertTemplate);
  els.configTabFix.addEventListener('click', fixIndentTabs);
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
