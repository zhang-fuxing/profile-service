/**
 * YAML 编辑器增强（零依赖）：行号栏、缩进操作、粘贴纠错、缩进体检、按行定位。
 *
 * 解决的问题：在浏览器里手写 YAML 时缩进极易出错——Tab 与空格混用、多敲少敲一格
 * 导致层级错位、`key:value` 漏空格变成普通字符串。
 *
 * 刻意不做自动格式化：YAML 重新序列化会丢注释、改锚点与文本块风格，
 * 反而更容易把用户写好的配置改坏。体检只提示，改动一律交给使用者。
 */

export interface IndentIssue {
  line: number;
  level: 'error' | 'warn';
  message: string;
}

export interface YamlEditorOptions {
  /** 行号容器（内部会自建 .yaml-gutter-inner 承载行号） */
  gutter?: HTMLElement | null;
  /** 体检状态栏容器 */
  status?: HTMLElement | null;
  /** 每层缩进空格数，默认 2 */
  indent?: number;
  /** Ctrl/⌘+S 回调 */
  onSave?: () => void;
  /** 需要提示用户时回调（如粘贴内容含 Tab） */
  onNotice?: (message: string) => void;
  /** 每次体检结果变化时回调 */
  onLint?: (issues: IndentIssue[]) => void;
}

export interface YamlEditorInstance {
  refresh(): void;
  lint(): IndentIssue[];
  issues(): IndentIssue[];
  reveal(line: number): void;
  focus(): void;
  getValue(): string;
  setValue(value: string): void;
  /** 把行首缩进里的 Tab 换成空格，返回改动的行数 */
  convertIndentTabs(): number;
  /** 解绑全局监听（路由切换时调用，避免重复注册 resize/ResizeObserver） */
  dispose(): void;
}

const DEFAULT_INDENT = 2;

function spaces(count: number): string {
  return new Array(count + 1).join(' ');
}

/** 每行的起始下标，用于把「行号」换算成字符偏移。 */
function lineStarts(value: string): number[] {
  const starts = [0];
  for (let index = 0; index < value.length; index++) {
    if (value.charCodeAt(index) === 10) {
      starts.push(index + 1);
    }
  }
  return starts;
}

/** 行首连续空格数；遇到非空格（含 Tab）立即停止。 */
function leadingSpaces(line: string): number {
  let count = 0;
  while (count < line.length && line.charAt(count) === ' ') {
    count++;
  }
  return count;
}

/**
 * 扫描全文的缩进问题。只做静态检查，不改内容。
 *
 * 多行文本块（`|` / `>`）内部的缩进由用户自由决定（只要整体比父级更深），
 * 因此进入文本块后按首个非空行的缩进整体放行，避免大量误报。
 */
export function scanIndent(value: string, indentWidth = DEFAULT_INDENT): IndentIssue[] {
  const lines = value.split('\n');
  const issues: IndentIssue[] = [];
  let blockIndent = -1; // >=0 表示正处于多行文本块内，值为块内容缩进基准
  let previousIndent = -1;
  let previousOpensBlock = false;

  for (let index = 0; index < lines.length; index++) {
    const raw = lines[index].replace(/\r$/, '');
    const lineNo = index + 1;
    const trimmed = raw.trim();
    if (!trimmed) {
      continue; // 空行不影响层级，也不检查
    }
    const indent = leadingSpaces(raw);

    // 多行文本块内部：缩进不减就整行放行，遇到更浅的非空行说明块已结束
    if (blockIndent >= 0) {
      if (indent >= blockIndent) {
        continue;
      }
      blockIndent = -1;
    }

    const body = raw.slice(indent);
    if (body.charAt(0) === '#') {
      previousIndent = indent; // 注释行允许任意缩进，只更新参考位置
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
        message: `缩进了 ${indent} 个空格，不是 ${indentWidth} 的倍数`
      });
    }

    // 3) 层级跳变：比上一行多出 2 格以上，且上一行并不是块起始行
    if (previousIndent >= 0 && indent > previousIndent + indentWidth && !previousOpensBlock) {
      issues.push({
        line: lineNo,
        level: 'warn',
        message: `比上一行多缩进 ${indent - previousIndent} 个空格，确认是否多敲了`
      });
    }

    // 去掉数组前缀后再看键值形态，`- key: value` 与 `key: value` 一视同仁
    const keyPart = body.replace(/^-( +|$)/, '');

    // 4) 数组项 `-` 后面缺空格：`-name: x` 会被解析成普通字符串而不是数组项
    if (/^-/.test(body) && !/^-( +|$)/.test(body)) {
      issues.push({ line: lineNo, level: 'error', message: '“-” 后面缺少空格，会被当成普通标量' });
    }

    // 5) 冒号后缺空格：`key:value` 在 YAML 里是普通字符串，键并不会生效
    if (/^[^\s:#"'[{]/.test(keyPart) && /^[^:]*:(?=\S)/.test(keyPart)) {
      issues.push({ line: lineNo, level: 'error', message: '冒号后面缺少空格，`键:值` 会被当成普通字符串' });
    }

    // 6) 行尾空白：通常无害，但常是误敲空格留下的痕迹，提示一下
    if (/[ \t]+$/.test(raw)) {
      issues.push({ line: lineNo, level: 'warn', message: '行尾有多余空格' });
    }

    previousIndent = indent;
    previousOpensBlock = /(:|\||>|\+) *$/.test(body) || /^- *$/.test(body);
    if (/[|>][+-]?$/.test(body)) {
      blockIndent = indent + 1; // 下一行缩进只要 >= 该值即视为文本块内容
    }
  }
  return issues;
}

/** 把编辑器挂到指定 textarea 上，返回操作句柄。 */
export function attach(textarea: HTMLTextAreaElement, options: YamlEditorOptions = {}): YamlEditorInstance {
  const indentWidth = options.indent || DEFAULT_INDENT;
  const unit = spaces(indentWidth);
  const gutter = options.gutter || null;
  const status = options.status || null;

  let gutterInner: HTMLElement | null = null;
  let lastLineCount = -1;
  let lastActive = -1;
  let lintTimer: number | undefined;
  let currentIssues: IndentIssue[] = [];

  /** 行号承载层：用 transform 跟随滚动，比设 scrollTop 更稳（不受可滚范围限制）。 */
  function ensureInner(): HTMLElement | null {
    if (!gutter) {
      return null;
    }
    if (!gutterInner) {
      gutterInner = gutter.querySelector<HTMLElement>('.yaml-gutter-inner');
      if (!gutterInner) {
        gutterInner = document.createElement('div');
        gutterInner.className = 'yaml-gutter-inner';
        gutter.appendChild(gutterInner);
      }
    }
    return gutterInner;
  }

  /** 行号栏与文本域共用行高，取计算值保证像素级对齐。 */
  function lineHeight(): number {
    const height = parseFloat(window.getComputedStyle(textarea).lineHeight);
    return height > 0 ? height : 21;
  }

  /** 重建行号（行数变化时才重建，避免每次输入都重排 DOM）。 */
  function renderGutter(): void {
    if (!gutter) {
      return;
    }
    const lines = textarea.value.split('\n').length;
    gutter.style.lineHeight = `${lineHeight()}px`;
    if (lines === lastLineCount) {
      return;
    }
    let html = '';
    for (let i = 1; i <= lines; i++) {
      html += `<div class="yaml-gutter-line" data-line="${i}">${i}</div>`;
    }
    const inner = ensureInner();
    if (inner) {
      inner.innerHTML = html;
    }
    lastLineCount = lines;
    lastActive = -1;
    highlightActive();
  }

  /** 只切换当前行号的高亮，成本与总行数无关。 */
  function highlightActive(): void {
    const inner = ensureInner();
    if (!inner) {
      return;
    }
    const active = textarea.value.slice(0, textarea.selectionStart).split('\n').length;
    if (active === lastActive) {
      return;
    }
    if (lastActive > 0 && inner.children[lastActive - 1]) {
      inner.children[lastActive - 1].classList.remove('is-active');
    }
    if (inner.children[active - 1]) {
      inner.children[active - 1].classList.add('is-active');
    }
    lastActive = active;
    // 光标移动时浏览器可能自己调整了滚动位置（且不派发 scroll 事件），这里补一次对齐
    syncScroll();
  }

  /** 行号栏跟随文本域纵向滚动：整体平移行号层，保证任意滚动量都能对齐。 */
  function syncScroll(): void {
    const inner = ensureInner();
    if (inner) {
      inner.style.transform = `translateY(${-textarea.scrollTop}px)`;
    }
  }

  /** 渲染体检结果：最多列 8 条，其余汇总，避免状态栏被刷屏。 */
  function renderStatus(issues: IndentIssue[]): void {
    if (!status) {
      return;
    }
    if (!issues.length) {
      status.className = 'yaml-status ok';
      status.textContent = `缩进正常 · ${indentWidth} 空格 · Tab 与 Shift+Tab 可整块调整`;
      return;
    }
    const errors = issues.filter((item) => item.level === 'error');
    status.className = `yaml-status ${errors.length ? 'err' : 'warn'}`;
    const head = (errors.length ? `${errors.length} 处会报错` : '')
      + (errors.length && issues.length > errors.length ? ' · ' : '')
      + (issues.length > errors.length ? `${issues.length - errors.length} 处建议检查` : '');
    let html = `<span class="yaml-status-head">${head}</span>`;
    issues.slice(0, 8).forEach((item) => {
      html += `<button type="button" class="yaml-issue ${item.level}" data-line="${item.line}">`
        + `第 ${item.line} 行 · ${item.message}</button>`;
    });
    if (issues.length > 8) {
      html += `<span class="yaml-status-more">另有 ${issues.length - 8} 处未列出</span>`;
    }
    status.innerHTML = html;
  }

  function lint(): IndentIssue[] {
    currentIssues = scanIndent(textarea.value, indentWidth);
    renderStatus(currentIssues);
    options.onLint?.(currentIssues);
    return currentIssues;
  }

  /** 输入后延迟体检，避免每次按键都全量扫描长文件。 */
  function scheduleLint(): void {
    window.clearTimeout(lintTimer);
    lintTimer = window.setTimeout(() => {
      lintTimer = undefined;
      lint();
    }, 120);
  }

  function afterEdit(): void {
    renderGutter();
    syncScroll();
    highlightActive();
    scheduleLint();
  }

  /** 跳到指定行并选中整行，用于错误定位。 */
  function reveal(line: number): void {
    const starts = lineStarts(textarea.value);
    if (!line || line < 1 || line > starts.length) {
      return;
    }
    const start = starts[line - 1];
    const end = line < starts.length ? starts[line] - 1 : textarea.value.length;
    textarea.focus();
    textarea.setSelectionRange(start, end);
    textarea.scrollTop = Math.max(0, (line - 1) * lineHeight() - textarea.clientHeight / 3);
    syncScroll();
    highlightActive();
    // 浏览器可能在下一帧才真正应用滚动，再对齐一次防止行号滞后一行
    window.requestAnimationFrame(syncScroll);
  }

  function insertText(text: string): void {
    textarea.setRangeText(text, textarea.selectionStart, textarea.selectionEnd, 'end');
    afterEdit();
  }

  /** 选区内每一行整体加一层缩进；空行不加，避免制造行尾空白。 */
  function indentSelection(): void {
    const value = textarea.value;
    const start = textarea.selectionStart;
    const end = textarea.selectionEnd;
    const lineStart = value.lastIndexOf('\n', start - 1) + 1;
    let lineEnd = value.indexOf('\n', end);
    if (lineEnd < 0) {
      lineEnd = value.length;
    } else if (end > start && value.charAt(end - 1) === '\n') {
      lineEnd = end - 1; // 选区止于行首时不要把下一行也算进来
    }
    const updated = value
      .slice(lineStart, lineEnd)
      .split('\n')
      .map((line) => (line.length ? unit + line : line))
      .join('\n');
    textarea.setRangeText(updated, lineStart, lineEnd, 'select');
    afterEdit();
  }

  /** 选区内每一行退一层缩进（最多去掉 2 个前导空格）。 */
  function outdentSelection(): void {
    const value = textarea.value;
    const start = textarea.selectionStart;
    const end = textarea.selectionEnd;
    const lineStart = value.lastIndexOf('\n', start - 1) + 1;
    let lineEnd = value.indexOf('\n', end);
    if (lineEnd < 0) {
      lineEnd = value.length;
    } else if (end > start && value.charAt(end - 1) === '\n') {
      lineEnd = end - 1;
    }
    const updated = value
      .slice(lineStart, lineEnd)
      .split('\n')
      .map((line) => line.replace(new RegExp(`^ {1,${indentWidth}}`), ''))
      .join('\n');
    textarea.setRangeText(updated, lineStart, lineEnd, 'select');
    afterEdit();
  }

  /** 根据上一行内容推断新行前缀；返回 null 表示不接管。 */
  function prefixFor(trimmed: string, indent: string): string | null {
    if (!trimmed || trimmed.charAt(0) === '#') {
      return indent;
    }
    if (/^-( *)$/.test(trimmed)) {
      return indent;
    }
    if (/^-\s+\S/.test(trimmed)) {
      // 数组项：`- key: v` 视为映射项，下一行与键对齐；`- 纯标量` 视为新一项
      return /:\s/.test(trimmed) || /:$/.test(trimmed) ? indent + unit : `${indent}- `;
    }
    if (/(:|\||>|[+-])\s*$/.test(trimmed)) {
      return indent + unit;
    }
    return indent;
  }

  /** Enter 自动缩进：只在光标位于行尾时接管，其它位置交给浏览器默认行为。 */
  function smartNewline(): boolean {
    const value = textarea.value;
    const start = textarea.selectionStart;
    if (start !== textarea.selectionEnd) {
      return false;
    }
    const lineStart = value.lastIndexOf('\n', start - 1) + 1;
    const lineEnd = value.indexOf('\n', start);
    if (start !== (lineEnd < 0 ? value.length : lineEnd)) {
      return false;
    }
    const line = value.slice(lineStart, start);
    const next = prefixFor(line.trim(), spaces(leadingSpaces(line)));
    if (next === null) {
      return false;
    }
    textarea.setRangeText(`\n${next}`, start, start, 'end');
    afterEdit();
    return true;
  }

  /** 行首空格外按 Backspace 时一次退 2 格，避免一格一格数空格。 */
  function deleteIndentChunk(): boolean {
    const start = textarea.selectionStart;
    if (start !== textarea.selectionEnd) {
      return false;
    }
    const lineStart = textarea.value.lastIndexOf('\n', start - 1) + 1;
    const before = textarea.value.slice(lineStart, start);
    if (before.length < indentWidth || before !== spaces(before.length) || before.length % indentWidth !== 0) {
      return false;
    }
    textarea.setRangeText('', start - indentWidth, start, 'end');
    afterEdit();
    return true;
  }

  /** 只把「行首缩进区」里的 Tab 换成空格，行内文本保持原样。 */
  function convertIndentTabs(): number {
    let changed = 0;
    const converted = textarea.value
      .split('\n')
      .map((line) => {
        const match = /^[ \t]+/.exec(line);
        if (!match || match[0].indexOf('\t') < 0) {
          return line;
        }
        changed++;
        let fixed = '';
        for (let i = 0; i < match[0].length; i++) {
          fixed += match[0].charAt(i) === '\t' ? unit : ' ';
        }
        return fixed + line.slice(match[0].length);
      })
      .join('\n');
    if (changed) {
      textarea.value = converted;
      afterEdit();
      lint();
    }
    return changed;
  }

  function onKeyDown(event: KeyboardEvent): void {
    const key = event.key;
    if ((event.ctrlKey || event.metaKey) && !event.altKey && (key === 's' || key === 'S')) {
      event.preventDefault();
      options.onSave?.();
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
  function onPaste(event: ClipboardEvent): void {
    const data = event.clipboardData?.getData('text');
    if (data == null || data.indexOf('\t') < 0) {
      return;
    }
    event.preventDefault();
    textarea.setRangeText(data.replace(/\t/g, unit), textarea.selectionStart, textarea.selectionEnd, 'end');
    options.onNotice?.(`粘贴内容中的 Tab 已转成 ${indentWidth} 个空格`);
    afterEdit();
  }

  /** 尺寸或字体变化后重新对齐行高与滚动位置。 */
  function onResize(): void {
    if (gutter) {
      gutter.style.lineHeight = `${lineHeight()}px`;
    }
    syncScroll();
  }

  function refresh(): void {
    renderGutter();
    syncScroll();
    highlightActive();
    lint();
  }

  /** 点击体检条目：跳到对应行。 */
  function onStatusClick(event: Event): void {
    const target = (event.target as HTMLElement).closest<HTMLElement>('.yaml-issue');
    if (target?.dataset.line) {
      reveal(Number(target.dataset.line));
    }
  }

  /** 点击行号：跳到该行。 */
  function onGutterClick(event: Event): void {
    const target = (event.target as HTMLElement).closest<HTMLElement>('.yaml-gutter-line');
    if (target?.dataset.line) {
      reveal(Number(target.dataset.line));
    }
  }

  /**
   * 行号栏是装饰层，滚轮落在它上面时浏览器只会滚整个页面。
   * 这里把滚轮转给文本域，鼠标停在行号上也能正常滚动正文。
   */
  function onGutterWheel(event: WheelEvent): void {
    event.preventDefault();
    const unit = event.deltaMode === 1 ? lineHeight() : 1;
    textarea.scrollTop += event.deltaY * unit;
    if (event.deltaX) {
      textarea.scrollLeft += event.deltaX;
    }
  }

  let observer: ResizeObserver | null = null;

  textarea.addEventListener('keydown', onKeyDown);
  textarea.addEventListener('paste', onPaste);
  textarea.addEventListener('input', afterEdit);
  textarea.addEventListener('scroll', syncScroll);
  const cursorEvents = ['keyup', 'click', 'select', 'focus'] as const;
  cursorEvents.forEach((name) => textarea.addEventListener(name, highlightActive));
  status?.addEventListener('click', onStatusClick);
  gutter?.addEventListener('click', onGutterClick);
  gutter?.addEventListener('wheel', onGutterWheel, { passive: false });
  window.addEventListener('resize', onResize);
  if (typeof window.ResizeObserver === 'function') {
    observer = new window.ResizeObserver(onResize);
    observer.observe(textarea);
  }

  function dispose(): void {
    textarea.removeEventListener('keydown', onKeyDown);
    textarea.removeEventListener('paste', onPaste);
    textarea.removeEventListener('input', afterEdit);
    textarea.removeEventListener('scroll', syncScroll);
    cursorEvents.forEach((name) => textarea.removeEventListener(name, highlightActive));
    status?.removeEventListener('click', onStatusClick);
    gutter?.removeEventListener('click', onGutterClick);
    gutter?.removeEventListener('wheel', onGutterWheel);
    window.removeEventListener('resize', onResize);
    observer?.disconnect();
    observer = null;
    window.clearTimeout(lintTimer);
  }

  return {
    refresh,
    lint,
    issues: () => currentIssues.slice(),
    reveal,
    focus: () => textarea.focus(),
    getValue: () => textarea.value,
    setValue: (value: string) => {
      textarea.value = value ?? '';
      refresh();
    },
    convertIndentTabs,
    dispose
  };
}
