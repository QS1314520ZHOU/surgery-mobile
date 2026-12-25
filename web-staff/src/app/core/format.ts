import { Pipe, PipeTransform } from '@angular/core';

/**
 * 医护端统一展示口径：
 * - 列表/卡片日期：M月D日 HH:mm（跨年加年份）；详情/记录：yyyy-MM-dd HH:mm；
 *   今日时间线：HH:mm。后端原始串一律经此格式化，不直出；无法解析显示占位。
 * - 手术间：X号手术间（不重复后缀）；比率一位小数 %；周转分钟取整；
 *   缺失「—」；角标 99+；疼痛 x/10；版本写作「版本 x」；头像取姓名首字。
 */

interface ParsedDate {
  date: Date;
  hasDate: boolean;
  hasTime: boolean;
}

export function parseDateValue(value: unknown): ParsedDate | null {
  if (value == null) return null;
  if (typeof value === 'number') {
    if (!Number.isFinite(value) || value <= 0) return null;
    const ms = value > 1e11 ? value : value > 1e9 ? value * 1000 : NaN;
    if (Number.isNaN(ms)) return null;
    const date = new Date(ms);
    return Number.isNaN(date.getTime()) ? null : { date, hasDate: true, hasTime: true };
  }
  const raw = String(value).trim();
  if (!raw || raw === '—' || raw === '-' || raw.toLowerCase() === 'null') return null;

  // 带时区的 ISO 串交给 Date 解析，避免本地构造丢时区。
  if (/T.*(Z|[+-]\d{2}:?\d{2})$/i.test(raw)) {
    const t = Date.parse(raw);
    return Number.isNaN(t) ? null : { date: new Date(t), hasDate: true, hasTime: true };
  }
  let m = raw.match(
    /^(\d{4})[-/](\d{1,2})[-/](\d{1,2})(?:[ T](\d{1,2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?)?/
  );
  if (!m) {
    // 紧凑串 yyyyMMddHHmm[ss]
    m = raw.match(/^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?$/);
  }
  if (m) {
    const [, y, mo, d, h, mi, s] = m;
    const date = new Date(+y, +mo - 1, +d, +(h ?? 0), +(mi ?? 0), +(s ?? 0));
    if (Number.isNaN(date.getTime())) return null;
    return { date, hasDate: true, hasTime: h !== undefined };
  }
  m = raw.match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?$/);
  if (m) {
    const now = new Date();
    const date = new Date(now.getFullYear(), now.getMonth(), now.getDate(), +m[1], +m[2], +(m[3] ?? 0));
    return { date, hasDate: false, hasTime: true };
  }
  return null;
}

const pad = (n: number): string => String(n).padStart(2, '0');
const hhmm = (d: Date): string => `${pad(d.getHours())}:${pad(d.getMinutes())}`;

/** 列表/卡片：M月D日 HH:mm，跨年加年份；纯日期不虚构时刻。 */
export function formatListDate(value: unknown, fallback = '—'): string {
  const p = parseDateValue(value);
  if (!p) return fallback;
  if (!p.hasDate) return hhmm(p.date);
  const year = p.date.getFullYear() !== new Date().getFullYear() ? `${p.date.getFullYear()}年` : '';
  const day = `${year}${p.date.getMonth() + 1}月${p.date.getDate()}日`;
  return p.hasTime ? `${day} ${hhmm(p.date)}` : day;
}

/** 纯日期（班次日/每日量/周期）：M月D日，跨年加年份。 */
export function formatDay(value: unknown, fallback = '—'): string {
  const p = parseDateValue(value);
  if (!p || !p.hasDate) return fallback;
  const year = p.date.getFullYear() !== new Date().getFullYear() ? `${p.date.getFullYear()}年` : '';
  return `${year}${p.date.getMonth() + 1}月${p.date.getDate()}日`;
}

/** 详情/记录：yyyy-MM-dd HH:mm；纯日期只到日。 */
export function formatDetailDate(value: unknown, fallback = '—'): string {
  const p = parseDateValue(value);
  if (!p) return fallback;
  if (!p.hasDate) return hhmm(p.date);
  const day = `${p.date.getFullYear()}-${pad(p.date.getMonth() + 1)}-${pad(p.date.getDate())}`;
  return p.hasTime ? `${day} ${hhmm(p.date)}` : day;
}

/** 今日时间线：HH:mm。 */
export function formatTime(value: unknown, fallback = '—'): string {
  const p = parseDateValue(value);
  return p && p.hasTime ? hhmm(p.date) : fallback;
}

/**
 * 手术间统一「X号手术间」：兼容后端「3」「3间」「3号间」「手术间3」「3号手术间」，
 * 不重复后缀；非编号名称（如「急诊手术间」）原样保留；「未分配」保留。
 */
export function roomLabel(value: unknown, fallback = '—'): string {
  const raw = String(value ?? '').trim().replace(/\s+/g, '');
  if (!raw || raw === '—' || raw === '-') return fallback;
  if (raw === '未分配' || raw === '未分配手术间') return '未分配';
  const core = raw
    .replace(/^手术间/, '')
    .replace(/号?手术间$/, '')
    .replace(/号?间$/, '')
    .replace(/号$/, '');
  if (!core) return fallback;
  // 编号型（数字/字母数字，如 3、03、A1）补齐「号手术间」；名称型不硬拼。
  if (/^[A-Za-z]?\d+$/.test(core)) return `${core}号手术间`;
  return raw.includes('手术间') ? raw : core;
}

/** 看板大字版：编号型只显示「X号」（下方小字「手术间」），名称型显示全名。 */
export function roomShort(value: unknown, fallback = '—'): string {
  const label = roomLabel(value, fallback);
  const m = label.match(/^([A-Za-z]?\d+)号手术间$/);
  return m ? `${m[1]}号` : label;
}

function toNumber(value: unknown): number | null {
  if (typeof value === 'number') return Number.isFinite(value) ? value : null;
  if (typeof value === 'string' && value.trim() !== '') {
    const n = Number(value.trim().replace(/%$/, ''));
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

/** 比率：0-1 或百分比数值统一一位小数 %；缺失「—」。 */
export function percentLabel(value: unknown, fallback = '—'): string {
  const n = toNumber(value);
  if (n === null) return fallback;
  const pct = Math.abs(n) <= 1 ? n * 100 : n;
  return `${pct.toFixed(1)}%`;
}

/** 进度条宽度（0-100），与 percentLabel 同口径。 */
export function percentValue(value: unknown): number {
  const n = toNumber(value);
  if (n === null) return 0;
  const pct = Math.abs(n) <= 1 ? n * 100 : n;
  return Math.min(100, Math.max(0, pct));
}

/** 周转：分钟取整；缺失「—」。 */
export function turnoverLabel(value: unknown, fallback = '—'): string {
  const n = toNumber(value);
  return n === null ? fallback : `${Math.round(n)} 分钟`;
}

/** 疼痛：x/10；已带 /10 或描述性文本不重复拼接；缺失「—」。 */
export function painLabel(value: unknown, fallback = '—'): string {
  if (value == null || String(value).trim() === '') return fallback;
  const raw = String(value).trim();
  const m = raw.match(/^(\d+(?:\.\d+)?)\s*(?:分|\/\s*10)?$/);
  if (m) return `${Number(m[1])}/10`;
  return raw;
}

/** 版本：「版本 x」，兼容 v2 / 版本：2 / 2。 */
export function versionLabel(value: unknown, fallback = '—'): string {
  if (value == null || String(value).trim() === '') return fallback;
  const core = String(value).trim().replace(/^版本[:：]?\s*/, '').replace(/^[vV]\s*/, '');
  return core ? `版本 ${core}` : fallback;
}

/** 角标：超过 99 显示 99+。 */
export function badgeLabel(value: unknown): string {
  const n = toNumber(value);
  if (n === null || n <= 0) return '';
  return n > 99 ? '99+' : String(Math.round(n));
}

/** 头像：姓名首字；缺失「—」。 */
export function initialLabel(name: unknown, fallback = '—'): string {
  const raw = String(name ?? '').trim();
  if (!raw || raw === '—') return fallback;
  return [...raw][0];
}

/** maxlength 提交前校验：超限返回报错文案，未超限返回空串。 */
export function lengthError(value: string | null | undefined, max: number, label: string): string {
  const len = (value ?? '').length;
  return len > max ? `${label}不能超过 ${max} 字（当前 ${len} 字），请删减后再提交。` : '';
}

@Pipe({ name: 'listDate' })
export class ListDatePipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return formatListDate(value, fallback); }
}
@Pipe({ name: 'detailDate' })
export class DetailDatePipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return formatDetailDate(value, fallback); }
}
@Pipe({ name: 'dayLabel' })
export class DayLabelPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return formatDay(value, fallback); }
}
@Pipe({ name: 'timeLabel' })
export class TimeLabelPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return formatTime(value, fallback); }
}
@Pipe({ name: 'roomLabel' })
export class RoomLabelPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return roomLabel(value, fallback); }
}
@Pipe({ name: 'roomShort' })
export class RoomShortPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return roomShort(value, fallback); }
}
@Pipe({ name: 'percentLabel' })
export class PercentLabelPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return percentLabel(value, fallback); }
}
@Pipe({ name: 'painLabel' })
export class PainLabelPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return painLabel(value, fallback); }
}
@Pipe({ name: 'versionLabel' })
export class VersionLabelPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return versionLabel(value, fallback); }
}
@Pipe({ name: 'badgeLabel' })
export class BadgeLabelPipe implements PipeTransform {
  transform(value: unknown): string { return badgeLabel(value); }
}
@Pipe({ name: 'initialLabel' })
export class InitialLabelPipe implements PipeTransform {
  transform(value: unknown, fallback = '—'): string { return initialLabel(value, fallback); }
}
