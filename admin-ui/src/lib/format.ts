/**
 * 时间格式化：后端时间戳是 ISO-8601 且可能带纳秒，直接展示太长。
 */

/** 把小数秒裁到 3 位，兼容 V8 之外的解析实现。 */
function normalize(value: string): string {
  return value.replace(/(\.\d{3})\d+/, '$1');
}

/**
 * ISO 时间转本地时间文本。
 *
 * @param value  ISO 时间字符串
 * @param withDate 是否带上日期，默认 true；只展示时分秒时传 false
 */
export function formatTime(value?: string | null, withDate = true): string {
  if (!value) return '-';
  const date = new Date(normalize(String(value)));
  if (Number.isNaN(date.getTime())) return String(value);
  const pad = (input: number) => String(input).padStart(2, '0');
  const time = `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
  if (!withDate) return time;
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${time}`;
}
