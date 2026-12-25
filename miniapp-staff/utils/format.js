// 时间与文案格式化（字段可选兼容，缺失显示占位不推断；后端原始串不直出）
// 日期口径：列表/卡片 M月D日 HH:mm（跨年加年份）；详情/记录 yyyy-MM-dd HH:mm；今日内时间线 HH:mm
function pad(n) { return n < 10 ? '0' + n : '' + n; }
// 解析为 {date, hasDate, hasTime}：带时区（Z/±HH:mm，T 或空格分隔）按时区转本地；
// 无时区按本地墙钟；纯日期不虚构时刻；纯时刻按今日；紧凑串 yyyyMMddHHmm[ss] 兼容。
// 组件越界（如 13 月）视为无法解析，不靠 Date 滚动溢出冒充有效时间。
function parseInfo(v) {
  if (v == null || v === '') return null;
  if (v instanceof Date) return isNaN(v.getTime()) ? null : { date: v, hasDate: true, hasTime: true };
  if (typeof v === 'number') {
    if (!isFinite(v) || v <= 0) return null;
    const ms = v > 1e11 ? v : v > 1e9 ? v * 1000 : NaN;
    if (isNaN(ms)) return null;
    const d = new Date(ms);
    return isNaN(d.getTime()) ? null : { date: d, hasDate: true, hasTime: true };
  }
  const s = String(v).trim();
  if (!s || s === '—' || s === '-' || s.toLowerCase() === 'null') return null;
  let m = s.match(/^(\d{4})[-/](\d{1,2})[-/](\d{1,2})(?:[ T](\d{1,2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?\s*(Z|[+-]\d{2}:?\d{2})?)?$/i);
  if (!m) m = s.match(/^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?$/);
  if (m) {
    const y = +m[1], mo = +m[2], da = +m[3], h = m[4] == null ? 0 : +m[4],
      mi = m[5] == null ? 0 : +m[5], sec = m[6] == null ? 0 : +m[6];
    if (mo < 1 || mo > 12 || da < 1 || da > 31 || h > 23 || mi > 59 || sec > 59) return null;
    if (m[7]) { // 带时区：交给 Date 解析后转本地，不截串当本地时间
      const t = Date.parse(s.replace(' ', 'T'));
      if (isNaN(t)) return null;
      return { date: new Date(t), hasDate: true, hasTime: true };
    }
    const d = new Date(y, mo - 1, da, h, mi, sec);
    if (d.getFullYear() !== y || d.getMonth() !== mo - 1 || d.getDate() !== da) return null;
    return { date: d, hasDate: true, hasTime: m[4] != null };
  }
  m = s.match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?$/);
  if (m) {
    if (+m[1] > 23 || +m[2] > 59 || +(m[3] || 0) > 59) return null;
    const now = new Date();
    return { date: new Date(now.getFullYear(), now.getMonth(), now.getDate(), +m[1], +m[2], +(m[3] || 0)),
      hasDate: false, hasTime: true };
  }
  return null;
}
function parse(v) { const p = parseInfo(v); return p ? p.date : null; }
function clockOf(d) { return pad(d.getHours()) + ':' + pad(d.getMinutes()); }
// 列表/卡片：M月D日 HH:mm，跨年加年份；纯日期只到日、纯时刻只到分；无法解析不直出原始串
function fmtTime(v, fallback) {
  const p = parseInfo(v);
  if (!p) return fallback == null ? '待定' : fallback;
  if (!p.hasDate) return clockOf(p.date);
  const d = p.date;
  const year = d.getFullYear() !== new Date().getFullYear() ? d.getFullYear() + '年' : '';
  const day = year + (d.getMonth() + 1) + '月' + d.getDate() + '日';
  return p.hasTime ? day + ' ' + clockOf(d) : day;
}
// 详情/记录：yyyy-MM-dd HH:mm；纯日期只到日、纯时刻只到分
function fmtDateTime(v, fallback) {
  const p = parseInfo(v);
  if (!p) return fallback == null ? '—' : fallback;
  if (!p.hasDate) return clockOf(p.date);
  const d = p.date;
  const day = d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
  return p.hasTime ? day + ' ' + clockOf(d) : day;
}
// 今日内时间线：HH:mm（调用方保证为当日时刻，如排班所选日期内）；纯日期无时刻不虚构
function fmtClock(v, fallback) {
  const p = parseInfo(v);
  if (!p || !p.hasTime) return fallback == null ? '待定' : fallback;
  return clockOf(p.date);
}
function isToday(v) {
  const p = parseInfo(v);
  if (!p || !p.hasDate) return false;
  const now = new Date(), d = p.date;
  return d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate();
}
// 时间线节点：今日内 HH:mm，非今日按详情口径 yyyy-MM-dd HH:mm
function fmtTimeline(v, fallback) {
  const p = parseInfo(v);
  if (!p) return fallback == null ? '' : fallback;
  if (!p.hasDate) return clockOf(p.date);
  return isToday(v) && p.hasTime ? fmtClock(v) : fmtDateTime(v);
}
function fmtDate(v, fallback) {
  const p = parseInfo(v);
  if (!p || !p.hasDate) return fallback == null ? '—' : fallback;
  const d = p.date;
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
}
function todayStr() { return fmtDate(new Date()); }
// 复合串（周期/系统文案）中的日期时间片段统一转本地格式化，其余文案原样保留；
// 含小数秒与时区后缀一并消费，不残留 .000Z / +08:00，也不把 UTC 当本地。
const EMBEDDED_DT = /\d{4}[-/]\d{1,2}[-/]\d{1,2}[ T]\d{1,2}:\d{2}(?::\d{2}(?:\.\d+)?)?\s*(?:Z|[+-]\d{2}:?\d{2})?/gi;
function fmtEmbeddedTime(v) {
  if (v == null || v === '') return '';
  return String(v).replace(EMBEDDED_DT, s => fmtDateTime(s, '—'));
}
// 周期串：日期片段到日、日期时间片段到分（本地时区）
function fmtPeriodText(v) {
  if (v == null || v === '') return '';
  return String(v).replace(
    /\d{4}[-/]\d{1,2}[-/]\d{1,2}(?:[ T]\d{1,2}:\d{2}(?::\d{2}(?:\.\d+)?)?\s*(?:Z|[+-]\d{2}:?\d{2})?)?/gi,
    s => (/[ T]\d/.test(s) ? fmtDateTime(s, '—') : fmtDate(s, '—')));
}
// 通用字段值（文书行/摘要来源等）：整串为日期时间按详情口径；标签为时间类但解析不了显「—」
// 不直出原始串；其余文本仅替换内嵌的 ISO 日期时间片段。
function fmtValueText(label, v) {
  if (v == null || String(v).trim() === '') return '未记录';
  const raw = String(v).trim();
  if (parseInfo(raw)) return fmtDateTime(raw);
  if (/时间|日期|time|date/i.test(label || '')) return '—';
  return fmtEmbeddedTime(raw);
}
function orDash(v) { return v == null || v === '' ? '未记录' : String(v); }
// 手术间统一「X号手术间」；已含「手术间」不重复拼接；无法归一的原样保留不推断
function roomLabel(v, fallback) {
  if (v == null || String(v).trim() === '') return fallback == null ? '手术间待定' : fallback;
  const s = String(v).trim();
  if (s.includes('手术间')) return s;
  if (/^\d+$/.test(s)) return s + '号手术间';
  if (/^\d+号$/.test(s)) return s + '手术间';
  if (/^[一二三四五六七八九十百]+号$/.test(s)) return s + '手术间';
  return s;
}
// rate 兼容 0-1 与百分比，统一一位小数；分母为 0 时后端返回 null，不画假率
function fmtRate(rate) {
  if (rate == null || rate === '' || isNaN(Number(rate))) return '—';
  const n = Number(rate);
  return (n <= 1 ? n * 100 : n).toFixed(1) + '%';
}
// 缺失计数显示「—」，不以 0 冒充
function fmtCount(v) {
  if (v == null || v === '' || isNaN(Number(v))) return '—';
  return String(Number(v));
}
// 周转分钟取整；缺失显示占位
function fmtMinutes(v, fallback) {
  if (v == null || v === '' || isNaN(Number(v))) return fallback == null ? '—' : fallback;
  return String(Math.round(Number(v)));
}
// 角标封顶 99+
function badgeText(n) {
  if (n == null || isNaN(Number(n)) || Number(n) <= 0) return '';
  return Number(n) > 99 ? '99+' : String(Number(n));
}
// 疼痛分 x/10；缺失「—」
function fmtPain(v) {
  if (v == null || v === '' || isNaN(Number(v))) return '—';
  return Number(v) + '/10';
}
// 版本号统一「版本 x」（去掉 v 前缀）
function versionLabel(v) {
  if (v == null || v === '') return '';
  return '版本 ' + String(v).trim().replace(/^[vV]/, '');
}
// 头像取姓名首字；缺失用占位字
function firstChar(name, fallback) {
  const s = name == null ? '' : String(name).trim();
  return s ? s.charAt(0) : (fallback || '患');
}
// 提交前长度校验：超限返回明确报错文案，未超限返回 ''
function lenError(value, max, label) {
  const len = value == null ? 0 : String(value).length;
  return len > max ? label + '超过' + max + '字（当前' + len + '字），请删减后提交' : '';
}
function stageLabel(stage) {
  return { preop: '术前', day: '手术当天', postop: '术后', all: '全部' }[stage] || stage || '';
}
// 数据库 sex 为 male/female，界面统一显示 男/女
function sexLabel(sex) {
  if (sex === 'male' || sex === '男' || sex === 'm') return '男';
  if (sex === 'female' || sex === '女' || sex === 'f') return '女';
  return sex ? String(sex) : '';
}
function taskStatusLabel(status) {
  return { pending: '待处理', processing: '处理中', processed: '已处理', done: '已处理' }[status] || status || '待处理';
}
function reviewStatusLabel(status) {
  return { pending: '待审核', approved: '已审核', reviewed: '已审核', returned: '已退回' }[status] || status || '';
}
function qualityStatusLabel(status) {
  return { open: '待整改', rectified: '待复核', closed: '已关闭', reopened: '已退回' }[status] || status || '';
}
module.exports = {
  parse, parseInfo, fmtTime, fmtDateTime, fmtClock, fmtTimeline, fmtDate, fmtPeriodText,
  fmtEmbeddedTime, fmtValueText, todayStr,
  orDash, roomLabel, fmtRate, fmtCount, fmtMinutes, badgeText, fmtPain, versionLabel,
  firstChar, lenError, stageLabel, sexLabel, taskStatusLabel, reviewStatusLabel, qualityStatusLabel
};
