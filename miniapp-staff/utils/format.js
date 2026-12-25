// 时间与文案格式化（字段可选兼容，缺失显示占位不推断；后端原始串不直出）
// 日期口径：列表/卡片 M月D日 HH:mm（跨年加年份）；详情/记录 yyyy-MM-dd HH:mm；今日内时间线 HH:mm
function pad(n) { return n < 10 ? '0' + n : '' + n; }
function parse(v) {
  if (v == null || v === '') return null;
  if (v instanceof Date) return isNaN(v.getTime()) ? null : v;
  if (typeof v === 'number') { const d = new Date(v); return isNaN(d.getTime()) ? null : d; }
  const s = String(v).trim();
  // 纯日期按本地日期解析，避免 UTC 午夜跨时区偏移一天
  const m = s.match(/^(\d{4})-(\d{1,2})-(\d{1,2})$/);
  if (m) return new Date(+m[1], +m[2] - 1, +m[3]);
  const d = new Date(s.includes('T') ? s : s.replace(' ', 'T'));
  if (!isNaN(d.getTime())) return d;
  const d2 = new Date(s);
  return isNaN(d2.getTime()) ? null : d2;
}
// 列表/卡片：M月D日 HH:mm，跨年加年份；无法解析不直出原始串
function fmtTime(v, fallback) {
  const d = parse(v);
  if (!d) return fallback == null ? '待定' : fallback;
  const year = d.getFullYear() !== new Date().getFullYear() ? d.getFullYear() + '年' : '';
  return year + (d.getMonth() + 1) + '月' + d.getDate() + '日 ' + pad(d.getHours()) + ':' + pad(d.getMinutes());
}
// 详情/记录：yyyy-MM-dd HH:mm
function fmtDateTime(v, fallback) {
  const d = parse(v);
  if (!d) return fallback == null ? '—' : fallback;
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()) +
    ' ' + pad(d.getHours()) + ':' + pad(d.getMinutes());
}
// 今日内时间线：HH:mm（调用方保证为当日时刻，如排班所选日期内）
function fmtClock(v, fallback) {
  const d = parse(v);
  if (!d) return fallback == null ? '待定' : fallback;
  return pad(d.getHours()) + ':' + pad(d.getMinutes());
}
function isToday(v) {
  const d = parse(v);
  if (!d) return false;
  const now = new Date();
  return d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate();
}
// 时间线节点：今日内 HH:mm，非今日按详情口径 yyyy-MM-dd HH:mm
function fmtTimeline(v, fallback) {
  if (!parse(v)) return fallback == null ? '' : fallback;
  return isToday(v) ? fmtClock(v) : fmtDateTime(v);
}
function fmtDate(v, fallback) {
  const d = parse(v);
  if (!d) return fallback == null ? '—' : fallback;
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
}
function todayStr() { return fmtDate(new Date()); }
// 周期等复合串中的日期片段统一格式化，其余文案原样保留
function fmtPeriodText(v) {
  if (v == null || v === '') return '';
  return String(v).replace(/\d{4}-\d{1,2}-\d{1,2}(?:[ T]\d{1,2}:\d{2}(?::\d{2})?)?/g,
    s => (s.length > 10 ? fmtDateTime(s, s) : fmtDate(s, s)));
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
  parse, fmtTime, fmtDateTime, fmtClock, fmtTimeline, isToday, fmtDate, fmtPeriodText, todayStr,
  orDash, roomLabel, fmtRate, fmtCount, fmtMinutes, badgeText, fmtPain, versionLabel,
  firstChar, lenError, stageLabel, sexLabel, taskStatusLabel, reviewStatusLabel, qualityStatusLabel
};
