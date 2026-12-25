import { Pipe, PipeTransform } from '@angular/core';

/**
 * 全站统一展示格式化（患者端）。
 * 后端原始串（ISO / "yyyy-MM-dd HH:mm:ss" / "MM-dd HH:mm" / 纯时间等）一律经此格式化，不直出。
 *
 * 日期口径：
 * - list（列表/卡片）：M月D日 HH:mm，跨年加年份（yyyy年M月D日 HH:mm）
 * - detail（详情/记录）：yyyy-MM-dd HH:mm
 * - time（今日时间线）：HH:mm
 * - timeline（时间线节点）：今日只显 HH:mm，非今日按 list 口径
 * 原始串只有日期没有时间时不虚构 00:00，只显日期部分；缺失/无法解析显「—」。
 */
export type FmtDateMode = 'list' | 'detail' | 'time' | 'timeline';

interface ParsedDate {
  year: number; month: number; day: number;
  hour: number; minute: number;
  hasDate: boolean; hasTime: boolean;
}

function fromDate(d: Date): ParsedDate | null {
  if (Number.isNaN(d.getTime())) return null;
  return {
    year: d.getFullYear(), month: d.getMonth() + 1, day: d.getDate(),
    hour: d.getHours(), minute: d.getMinutes(), hasDate: true, hasTime: true,
  };
}

export function parseDateValue(value: unknown): ParsedDate | null {
  if (value === null || value === undefined || value === '') return null;
  if (value instanceof Date) return fromDate(value);
  if (typeof value === 'number') {
    // 兼容秒/毫秒时间戳
    return fromDate(new Date(value < 1e11 ? value * 1000 : value));
  }
  const s = String(value).trim();
  if (!s) return null;
  // 带时区（Z / ±hh:mm）的 ISO 串交给 Date 换算到本地时区
  if (/T/.test(s) && /(Z|[+-]\d{2}:?\d{2})$/i.test(s)) return fromDate(new Date(s));

  let m = s.match(/^(\d{4})[-/](\d{1,2})[-/](\d{1,2})(?:[T ](\d{1,2}):(\d{2})(?::(\d{2}))?)?/);
  if (!m) m = s.match(/^(\d{4})年(\d{1,2})月(\d{1,2})日(?:\s*(\d{1,2}):(\d{2}))?/);
  if (m) {
    const p: ParsedDate = {
      year: +m[1], month: +m[2], day: +m[3],
      hour: m[4] ? +m[4] : 0, minute: m[5] ? +m[5] : 0,
      hasDate: true, hasTime: !!m[4],
    };
    return valid(p) ? p : null;
  }
  // 无年份的 MM-dd HH:mm / M月D日 HH:mm：按当年理解
  m = s.match(/^(\d{1,2})[-/](\d{1,2})(?:[T ](\d{1,2}):(\d{2}))?/)
    || s.match(/^(\d{1,2})月(\d{1,2})日(?:\s*(\d{1,2}):(\d{2}))?/);
  if (m) {
    const p: ParsedDate = {
      year: new Date().getFullYear(), month: +m[1], day: +m[2],
      hour: m[3] ? +m[3] : 0, minute: m[4] ? +m[4] : 0,
      hasDate: true, hasTime: !!m[3],
    };
    return valid(p) ? p : null;
  }
  // 纯时间 HH:mm(:ss)
  m = s.match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?$/);
  if (m) {
    const now = new Date();
    const p: ParsedDate = {
      year: now.getFullYear(), month: now.getMonth() + 1, day: now.getDate(),
      hour: +m[1], minute: +m[2], hasDate: false, hasTime: true,
    };
    return valid(p) ? p : null;
  }
  return fromDate(new Date(s));
}

function valid(p: ParsedDate): boolean {
  return p.month >= 1 && p.month <= 12 && p.day >= 1 && p.day <= 31
    && p.hour >= 0 && p.hour <= 23 && p.minute >= 0 && p.minute <= 59;
}

const pad = (n: number) => String(n).padStart(2, '0');

export function formatDateValue(value: unknown, mode: FmtDateMode = 'list'): string {
  const p = parseDateValue(value);
  if (!p) return '—';
  const hm = `${pad(p.hour)}:${pad(p.minute)}`;
  if (mode === 'time') return p.hasTime ? hm : '—';
  if (!p.hasDate) return hm;
  if (mode === 'detail') {
    const d = `${p.year}-${pad(p.month)}-${pad(p.day)}`;
    return p.hasTime ? `${d} ${hm}` : d;
  }
  if (mode === 'timeline' && p.hasTime) {
    const now = new Date();
    if (p.year === now.getFullYear() && p.month === now.getMonth() + 1 && p.day === now.getDate()) {
      return hm;
    }
  }
  const yearPrefix = p.year !== new Date().getFullYear() ? `${p.year}年` : '';
  const d = `${yearPrefix}${p.month}月${p.day}日`;
  return p.hasTime ? `${d} ${hm}` : d;
}

/** 手术间统一「X号手术间」：后端给 "3" / "3号" / "手术间3" / "3号手术间" 都不重复拼接。 */
export function formatOperRoom(value: unknown): string {
  if (value === null || value === undefined) return '—';
  const s = String(value).trim().replace(/\s+/g, '');
  if (!s) return '—';
  let m = s.match(/^第?([0-9A-Za-z]+)号?手术间$/) || s.match(/^手术间第?([0-9A-Za-z]+)号?$/);
  if (m) return `${m[1]}号手术间`;
  m = s.match(/^([0-9A-Za-z]+)号?$/);
  if (m) return `${m[1]}号手术间`;
  if (s.includes('手术间')) return s; // 如「A区手术间」原样，不再拼接
  if (s.endsWith('号')) return `${s}手术间`;
  return s;
}

/** 比率：一位小数 %。入参 0~1 按比率换算，>1 视为已是百分数值；缺失「—」。 */
export function formatPercent(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—';
  const n = Number(value);
  if (!Number.isFinite(n)) return '—';
  const pct = Math.abs(n) <= 1 ? n * 100 : n;
  return `${pct.toFixed(1)}%`;
}

/** 周转时长（分钟）取整；缺失「—」。 */
export function formatTurnover(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—';
  const n = Number(value);
  if (!Number.isFinite(n)) return '—';
  return `${Math.round(n)} 分钟`;
}

/** 角标计数：超过 99 显 99+；缺失「—」。 */
export function formatBadge(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—';
  const n = Number(value);
  if (!Number.isFinite(n)) return '—';
  const v = Math.max(0, Math.floor(n));
  return v > 99 ? '99+' : String(v);
}

/** 疼痛评分「x/10」；缺失「—」。 */
export function formatPain(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—';
  const n = Number(value);
  if (!Number.isFinite(n)) return '—';
  return `${Number.isInteger(n) ? n : +n.toFixed(1)}/10`;
}

/** 版本统一「版本 x」：去掉后端可能带的「版本」/v 前缀，不重复；缺失「—」。 */
export function formatVersion(value: unknown): string {
  if (value === null || value === undefined) return '—';
  const s = String(value).trim().replace(/^版本\s*/, '').replace(/^[vV](?=\d)/, '');
  return s ? `版本 ${s}` : '—';
}

/** 头像姓名首字（脱敏名如「张*」取首字）；缺失用兜底字。 */
export function nameInitial(value: unknown, fallback = '患'): string {
  const s = value === null || value === undefined ? '' : String(value).trim();
  if (!s) return fallback;
  return Array.from(s)[0].toUpperCase();
}

@Pipe({ name: 'fmtDate' })
export class FmtDatePipe implements PipeTransform {
  transform(value: unknown, mode: FmtDateMode = 'list'): string {
    return formatDateValue(value, mode);
  }
}

@Pipe({ name: 'operRoom' })
export class OperRoomPipe implements PipeTransform {
  transform(value: unknown): string { return formatOperRoom(value); }
}

@Pipe({ name: 'fmtPercent' })
export class FmtPercentPipe implements PipeTransform {
  transform(value: unknown): string { return formatPercent(value); }
}

@Pipe({ name: 'fmtTurnover' })
export class FmtTurnoverPipe implements PipeTransform {
  transform(value: unknown): string { return formatTurnover(value); }
}

@Pipe({ name: 'badgeCount' })
export class BadgeCountPipe implements PipeTransform {
  transform(value: unknown): string { return formatBadge(value); }
}

@Pipe({ name: 'painScore' })
export class PainScorePipe implements PipeTransform {
  transform(value: unknown): string { return formatPain(value); }
}

@Pipe({ name: 'versionLabel' })
export class VersionLabelPipe implements PipeTransform {
  transform(value: unknown): string { return formatVersion(value); }
}

@Pipe({ name: 'nameInitial' })
export class NameInitialPipe implements PipeTransform {
  transform(value: unknown, fallback = '患'): string { return nameInitial(value, fallback); }
}
