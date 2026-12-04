/*
 * 管理台 YAML 编辑器增强（零依赖，纯 DOM）。
 *
 * 解决的核心问题：在网页 textarea 里手写 YAML 时缩进极易出错——Tab 与空格混用、
 * 多敲/少敲一个空格导致层级错位、冒号后漏空格让 `key:value` 变成普通字符串。
 * 这里提供四件事：
 *   1. 行号栏：与文本域严格同高同滚动，点错误行号可定位；
 *   2. 缩进操作：Tab / Shift+Tab 整块缩进、Enter 按上下文自动缩进、行首 Backspace 一次退 2 格；
 *   3. 粘贴纠错：粘贴内容中的 Tab 自动转成 2 个空格；
 *   4. 缩进体检：实时提示 Tab、非 2 倍数缩进、层级跳变、`-` 与 `:` 后缺空格等问题。
 *
 * 刻意不做「自动格式化」：YAML 重新序列化会丢掉注释、改变锚点与文本块风格，
 * 反而更容易把用户写好的配置改坏。体检只提示、不擅自改内容，改动一律交给用户确认。
 */
(function () {
  'use strict';

  var DEFAULT_INDENT = 2;

  /** 生成 n 个空格的字符串（不用 String.prototype.repeat 以外的花活，保持可读）。 */
  function spaces(n) {
    return new Array(n + 1).join(' ');
  }

  /** 每行的起始下标，用于把「行号」换算成 textarea 的字符偏移。 */
  function lineStarts(value) {
    var starts = [0];
    for (var i = 0; i < value.length; i++) {
      if (value.charCodeAt(i) === 10) {
        starts.push(i + 1);
      }
    }
    return starts;
  }

  /** 行首连续空格的个数；遇到非空格（含 Tab）立即停止。 */
  function leadingSpaces(line) {
    var count = 0;
    while (count < line.length && line.charAt(count) === ' ') {
      count++;
    }
    return count;
  }

  /** 取光标所在行的区间（不含换行符）。 */
  function lineRange(value, position) {
    var start = value.lastIndexOf('\n', position - 1) + 1;
    var end = value.indexOf('\n', position);
    return { start: start, end: end < 0 ? value.length : end };
  }

  /**
   * 扫描全文，返回缩进相关问题列表。只做静态检查，不改内容。
   *
   * 说明：多行文本块（`|` / `>`）内部的缩进由用户自由决定（只要整体比父级更深），
   * 因此进入文本块后按「首个非空行的缩进」作为基准整体跳过，避免大量误报。
   */
  function scanIndent(value, indentWidth) {
    var lines = value.split('\n');
    var issues = [];
    var blockIndent = -1;   // >=0 表示正处于多行文本块内，值为块内容缩进基准
    var previousIndent = -1;
    var previousOpensBlock = false;

    for (var index = 0; index < lines.length; index++) {
      var raw = lines[index].replace(/\r$/, '');
      var lineNo = index + 1;
      var trimmed = raw.trim();
      if (!trimmed) {
        continue;           // 空行不影响层级，也不检查
      }
      var indent = leadingSpaces(raw);

      // 多行文本块内部：缩进不减就整行放行，遇到更浅的非空行说明块已结束
      if (blockIndent >= 0) {
        if (indent >= blockIndent) {
          continue;
        }
        blockIndent = -1;
      }

      var body = raw.slice(indent);
      if (body.charAt(0) === '#') {
        previousIndent = indent;      // 注释行允许任意缩进，只更新参考位置
        previousOpensBlock = false;
        continue;
      }

      // 1) Tab 出现在缩进里：YAML 规范明确禁止，是最常见的「保存就报错」
      if (body.charAt(0) === '\t') {
        issues.push({ line: lineNo, level: 'error', message: '缩进里用了 Tab，YAML 只接受空格' });
        previousIndent = indent;
        continue;
      }

      // 2) 缩进不是 2 的倍数：多半是多敲或少敲了一个空格
      if (indent % indentWidth !== 0) {
        issues.push({
          line: lineNo,
          level: 'warn',
          message: '缩进了 ' + indent + ' 个空格，不是 ' + indentWidth + ' 的倍数'
        });
      }

      // 3) 层级跳变：比上一行多出 2 格以上，且上一行并不是块起始行
      if (previousIndent >= 0 && indent > previousIndent + indentWidth && !previousOpensBlock) {
        issues.push({
          line: lineNo,
          level: 'warn',
          message: '比上一行多缩进 ' + (indent - previousIndent) + ' 个空格，确认是否多敲了'
        });
      }

      // 去掉数组前缀后再看键值形态，`- key: value` 与 `key: value` 一视同仁
      var keyPart = body.replace(/^-( +|$)/, '');

      // 4) 数组项 `-` 后面缺空格：`-name: x` 会被解析成普通字符串而不是数组项
      if (/^-/.test(body) && !/^-( +|$)/.test(body)) {
        issues.push({ line: lineNo, level: 'error', message: '“-” 后面缺少空格，会被当成普通标量' });
      }

      // 5) 冒号后缺空格：`key:value` 在 YAML 里是普通字符串，键并不会生效
      if (/^[^\s:#"'\[{]/.test(keyPart) && /^[^:]*:(?=\S)/.test(keyPart)) {
        issues.push({ line: lineNo, level: 'error', message: '冒号后面缺少空格，`键:值` 会被当成普通字符串' });
      }

      // 6) 行尾空白：通常无害，但常是误敲空格留下的痕迹，提示一下
      if (/[ \t]+$/.test(raw)) {
        issues.push({ line: lineNo, level: 'warn', message: '行尾有多余空格' });
      }

      // 记录本行状态，供下一行判断「是否允许继续加深」
      previousIndent = indent;
      previousOpensBlock = /(:|\||>|\+) *$/.test(body) || /^- *$/.test(body);
      if (/[|>][+-]?$/.test(body)) {
        blockIndent = indent + 1;     // 下一行缩进只要 >= 该值即视为文本块内容
      }
    }
    return issues;
  }

  /**
   * 把编辑器挂到指定 textarea 上。
   *
   * @param textarea 目标文本域
   * @param options  { gutter, status, indent, onSave, onNotice, onLint }
   * @returns 实例：refresh / lint / reveal / setValue / getValue / convertIndentTabs / focus
   */
  function attach(textarea, options) {
    var opts = options || {};
    var indentWidth = opts.indent || DEFAULT_INDENT;
    var unit = spaces(indentWidth);
    var gutter = opts.gutter || null;
    var status = opts.status || null;
    var gutterInner = null;
    var lastLineCount = -1;
    var lastActive = -1;
    var lintTimer = null;
    var currentIssues = [];

    /** 行号栏内部承载层：用 transform 跟随滚动，比设 scrollTop 更稳（不受可滚范围限制）。 */
    function ensureInner() {
      if (!gutter) {
        return null;
      }
      if (!gutterInner) {
        gutterInner = gutter.querySelector('.yaml-gutter-inner');
        if (!gutterInner) {
          gutterInner = document.createElement('div');
          gutterInner.className = 'yaml-gutter-inner';
          gutter.appendChild(gutterInner);
        }
      }
      return gutterInner;
    }

    /** 行号栏与文本域共用行高，取计算值保证像素级对齐。 */
    function lineHeight() {
      var height = parseFloat(window.getComputedStyle(textarea).lineHeight);
      return height > 0 ? height : 21;
    }

    /** 重建行号（行数变化时才重建，避免每次输入都重排 DOM）。 */
    function renderGutter() {
      if (!gutter) {
        return;
      }
      var lines = textarea.value.split('\n').length;
      gutter.style.lineHeight = lineHeight() + 'px';
      if (lines === lastLineCount) {
        return;
      }
      var html = '';
      for (var i = 1; i <= lines; i++) {
        html += '<div class="yaml-gutter-line" data-line="' + i + '">' + i + '</div>';
      }
      ensureInner().innerHTML = html;
      lastLineCount = lines;
      lastActive = -1;
      highlightActive();
    }

    /** 只切换当前行号的高亮，成本与总行数无关。 */
    function highlightActive() {
      if (!gutter) {
        return;
      }
      var active = textarea.value.slice(0, textarea.selectionStart).split('\n').length;
      if (active === lastActive) {
        return;
      }
      var lines = ensureInner();
      if (!lines) {
        return;
      }
      if (lastActive > 0 && lines.children[lastActive - 1]) {
        lines.children[lastActive - 1].classList.remove('is-active');
      }
      if (lines.children[active - 1]) {
        lines.children[active - 1].classList.add('is-active');
      }
      lastActive = active;
      // 光标移动时浏览器可能自己调整了滚动位置（且不派发 scroll 事件），这里补一次对齐
      syncScroll();
    }

    /** 行号栏跟随文本域纵向滚动：整体平移行号层，保证任意滚动量都能对齐。 */
    function syncScroll() {
      var inner = ensureInner();
      if (inner) {
        inner.style.transform = 'translateY(' + (-textarea.scrollTop) + 'px)';
      }
    }

    /** 渲染体检结果：最多列 8 条，其余汇总为一行，避免状态栏被刷屏。 */
    function renderStatus(issues) {
      if (!status) {
        return;
      }
      if (!issues.length) {
        status.className = 'yaml-status ok';
        status.textContent = '缩进正常 · ' + indentWidth + ' 空格 · Tab 与 Shift+Tab 可整块调整';
        return;
      }
      var errors = issues.filter(function (item) { return item.level === 'error'; });
      status.className = 'yaml-status ' + (errors.length ? 'err' : 'warn');
      var head = (errors.length ? errors.length + ' 处会报错' : '') +
        (errors.length && issues.length > errors.length ? ' · ' : '') +
        (issues.length > errors.length ? (issues.length - errors.length) + ' 处建议检查' : '');
      var html = '<span class="yaml-status-head">' + head + '</span>';
      issues.slice(0, 8).forEach(function (item) {
        html += '<button type="button" class="yaml-issue ' + item.level + '" data-line="' + item.line + '">'
          + '第 ' + item.line + ' 行 · ' + item.message + '</button>';
      });
      if (issues.length > 8) {
        html += '<span class="yaml-status-more">另有 ' + (issues.length - 8) + ' 处未列出</span>';
      }
      status.innerHTML = html;
    }

    /** 立即体检。 */
    function lint() {
      currentIssues = scanIndent(textarea.value, indentWidth);
      renderStatus(currentIssues);
      if (opts.onLint) {
        opts.onLint(currentIssues);
      }
      return currentIssues;
    }

    /** 输入后延迟体检，避免每次按键都全量扫描长文件。 */
    function scheduleLint() {
      if (lintTimer) {
        window.clearTimeout(lintTimer);
      }
      lintTimer = window.setTimeout(function () {
        lintTimer = null;
        lint();
      }, 120);
    }

    /** 编辑完成后的统一收尾：行号、滚动、体检。 */
    function afterEdit() {
      renderGutter();
      syncScroll();
      highlightActive();
      scheduleLint();
    }

    /** 跳到指定行并选中整行，用于错误定位。 */
    function reveal(line) {
      var starts = lineStarts(textarea.value);
      if (!line || line < 1 || line > starts.length) {
        return;
      }
      var start = starts[line - 1];
      var end = line < starts.length ? starts[line] - 1 : textarea.value.length;
      textarea.focus();
      textarea.setSelectionRange(start, end);
      textarea.scrollTop = Math.max(0, (line - 1) * lineHeight() - textarea.clientHeight / 3);
      syncScroll();
      highlightActive();
      // 浏览器可能在下一帧才真正应用滚动，再对齐一次防止行号滞后一行
      window.requestAnimationFrame(syncScroll);
    }

    /** 在当前光标处插入文本，保留浏览器撤销栈。 */
    function insertText(text) {
      textarea.setRangeText(text, textarea.selectionStart, textarea.selectionEnd, 'end');
      afterEdit();
    }

    /** 选区内每一行整体加一层缩进；空行不加，避免制造行尾空白。 */
    function indentSelection() {
      var value = textarea.value;
      var start = textarea.selectionStart;
      var end = textarea.selectionEnd;
      var lineStart = value.lastIndexOf('\n', start - 1) + 1;
      var lineEnd = value.indexOf('\n', end);
      if (lineEnd < 0) {
        lineEnd = value.length;
      } else if (end > start && value.charAt(end - 1) === '\n') {
        lineEnd = end - 1;      // 选区止于行首时不要把下一行也算进来
      }
      var updated = value.slice(lineStart, lineEnd).split('\n').map(function (line) {
        return line.length ? unit + line : line;
      }).join('\n');
      textarea.setRangeText(updated, lineStart, lineEnd, 'select');
      afterEdit();
    }

    /** 选区内每一行退一层缩进（最多去掉 2 个前导空格）。 */
    function outdentSelection() {
      var value = textarea.value;
      var start = textarea.selectionStart;
      var end = textarea.selectionEnd;
      var lineStart = value.lastIndexOf('\n', start - 1) + 1;
      var lineEnd = value.indexOf('\n', end);
      if (lineEnd < 0) {
        lineEnd = value.length;
      } else if (end > start && value.charAt(end - 1) === '\n') {
        lineEnd = end - 1;
      }
      var updated = value.slice(lineStart, lineEnd).split('\n').map(function (line) {
        return line.replace(new RegExp('^ {1,' + indentWidth + '}'), '');
      }).join('\n');
      textarea.setRangeText(updated, lineStart, lineEnd, 'select');
      afterEdit();
    }

    /**
     * Enter 自动缩进：按当前行的语法角色给出下一行前缀。
     * 规则刻意保守——只在光标位于行尾时接管，其它位置交给浏览器默认行为。
     */
    function smartNewline() {
      var value = textarea.value;
      var start = textarea.selectionStart;
      if (start !== textarea.selectionEnd) {
        return false;
      }
      var range = lineRange(value, start);
      if (start !== range.end) {
        return false;                       // 光标在行中，不自动缩进
      }
      var line = value.slice(range.start, range.end);
      var indent = spaces(leadingSpaces(line));
      var trimmed = line.trim();
      var next = prefixFor(trimmed, indent);
      if (next === null) {
        return false;
      }
      textarea.setRangeText('\n' + next, start, start, 'end');
      afterEdit();
      return true;
    }

    /** 根据上一行内容推断新行前缀；返回 null 表示不接管。 */
    function prefixFor(trimmed, indent) {
      if (!trimmed) {
        return indent;                       // 空行回车：保持当前缩进
      }
      if (trimmed.charAt(0) === '#') {
        return indent;                       // 注释行回车：同级继续写注释
      }
      if (/^-( *)$/.test(trimmed)) {
        return indent;                       // 单独一个 "-"：下一行仍是同级
      }
      if (/^-\s+\S/.test(trimmed)) {
        // 数组项：`- key: v` 视为映射项，下一行与键对齐；`- 纯标量` 视为新一项
        return /:\s/.test(trimmed) || /:$/.test(trimmed) ? indent + unit : indent + '- ';
      }
      if (/(:|\||>|[+-])\s*$/.test(trimmed)) {
        return indent + unit;                // 块开始：子级加深一层
      }
      return indent;                         // 普通键值：同级继续
    }

    /** 行首空格外按 Backspace 时一次退 2 格，避免一格一格数空格。 */
    function deleteIndentChunk() {
      var start = textarea.selectionStart;
      if (start !== textarea.selectionEnd) {
        return false;
      }
      var range = lineRange(textarea.value, start);
      var before = textarea.value.slice(range.start, start);
      if (before.length < indentWidth || before !== spaces(before.length) || before.length % indentWidth !== 0) {
        return false;
      }
      textarea.setRangeText('', start - indentWidth, start, 'end');
      afterEdit();
      return true;
    }

    /** 只把「行首缩进区」里的 Tab 换成空格，行内文本保持原样。 */
    function convertIndentTabs() {
      var changed = 0;
      var converted = textarea.value.split('\n').map(function (line) {
        var match = /^[ \t]+/.exec(line);
        if (!match || match[0].indexOf('\t') < 0) {
          return line;
        }
        changed++;
        var fixed = '';
        for (var i = 0; i < match[0].length; i++) {
          fixed += match[0].charAt(i) === '\t' ? unit : ' ';
        }
        return fixed + line.slice(match[0].length);
      }).join('\n');
      if (changed) {
        textarea.value = converted;
        afterEdit();
        lint();
      }
      return changed;
    }

    function onKeyDown(event) {
      var key = event.key;
      if ((event.ctrlKey || event.metaKey) && !event.altKey && (key === 's' || key === 'S')) {
        event.preventDefault();
        if (opts.onSave) {
          opts.onSave();
        }
        return;
      }
      if (key === 'Tab') {
        event.preventDefault();
        if (event.shiftKey) {
          outdentSelection();
        } else if (textarea.selectionStart !== textarea.selectionEnd) {
          indentSelection();
        } else {
          insertText(unit);
        }
        return;
      }
      if (key === 'Enter' && !event.shiftKey && !event.ctrlKey && !event.altKey) {
        if (smartNewline()) {
          event.preventDefault();
        }
        return;
      }
      if (key === 'Backspace' && deleteIndentChunk()) {
        event.preventDefault();
      }
    }

    /** 粘贴时把 Tab 转空格：从别处复制的配置常带 Tab，直接存就是语法错误。 */
    function onPaste(event) {
      var data = event.clipboardData && event.clipboardData.getData('text');
      if (data == null || data.indexOf('\t') < 0) {
        return;
      }
      event.preventDefault();
      var converted = data.replace(/\t/g, unit);
      textarea.setRangeText(converted, textarea.selectionStart, textarea.selectionEnd, 'end');
      if (opts.onNotice) {
        opts.onNotice('粘贴内容中的 Tab 已转成 ' + indentWidth + ' 个空格');
      }
      afterEdit();
    }

    /** 尺寸或字体变化后重新对齐行高与滚动位置。 */
    function onResize() {
      if (gutter) {
        gutter.style.lineHeight = lineHeight() + 'px';
      }
      syncScroll();
    }

    function refresh() {
      renderGutter();
      syncScroll();
      highlightActive();
      lint();
    }

    // ---- 事件接线 ---------------------------------------------------------
    textarea.addEventListener('keydown', onKeyDown);
    textarea.addEventListener('paste', onPaste);
    textarea.addEventListener('input', afterEdit);
    textarea.addEventListener('scroll', syncScroll);
    ['keyup', 'click', 'select', 'focus'].forEach(function (name) {
      textarea.addEventListener(name, highlightActive);
    });
    if (status) {
      status.addEventListener('click', function (event) {
        var target = event.target.closest('.yaml-issue');
        if (target && target.dataset.line) {
          reveal(parseInt(target.dataset.line, 10));
        }
      });
    }
    if (gutter) {
      gutter.addEventListener('click', function (event) {
        var target = event.target.closest('.yaml-gutter-line');
        if (target && target.dataset.line) {
          reveal(parseInt(target.dataset.line, 10));
        }
      });
    }
    // 字体加载或容器缩放后行高可能变，重新对齐；用 ResizeObserver 覆盖拖拽改变高度的情况
    window.addEventListener('resize', onResize);
    if (typeof window.ResizeObserver === 'function') {
      new window.ResizeObserver(onResize).observe(textarea);
    }

    return {
      refresh: refresh,
      lint: lint,
      issues: function () { return currentIssues.slice(); },
      reveal: reveal,
      focus: function () { textarea.focus(); },
      getValue: function () { return textarea.value; },
      setValue: function (value) {
        textarea.value = value == null ? '' : value;
        refresh();
      },
      convertIndentTabs: convertIndentTabs
    };
  }

  window.GatewayYamlEditor = { attach: attach, scanIndent: scanIndent };
})();
