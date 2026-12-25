// 统一展示格式化口径（全小程序共用，页面不再直出后端原始串）：
// 日期：列表/卡片 fmtList「M月D日 HH:mm」（跨年加年份）；详情/记录 fmtDetail
//       「yyyy-MM-dd HH:mm」；今日内时间线 fmtTimeline「HH:mm」（非今日退回 fmtList）。
// 手术间 fmtRoom「X号手术间」（已含「手术间」不重复拼接）；
// 缺失计数 fmtCount「—」；角标 fmtBadge 封顶 99+；
// 疼痛分 fmtPain「x/10」；版本号 fmtVersion「版本 x」；头像首字 initial。
function pad(n) { return n < 10 ? '0' + n : '' + n; }

// 解析后端时间：Date / epoch 毫秒(或秒) / ISO 串 / 'yyyy-MM-dd HH:mm:ss' / 纯日期。
// 纯日期标记 dateOnly，避免补出假的 00:00。解析不了返回 null（绝不回显原始串）。
function parse(v) {
  if (v == null || v === '') return null;
  if (v instanceof Date) return isNaN(v.getTime()) ? null : { d: v, dateOnly: false };
  if (typeof v === 'number') {
    const ms = v < 1e11 ? v * 1000 : v; // 10 位秒级时间戳
    const d = new Date(ms);
    return isNaN(d.getTime()) ? null : { d, dateOnly: false };
  }
  const s = String(v).trim();
  if (!s) return null;
  const dateOnly = /^\d{4}-\d{2}-\d{2}$/.test(s);
  let d = new Date(s.includes('T') ? s : s.replace(' ', 'T'));
  if (isNaN(d.getTime())) d = new Date(s);
  return isNaN(d.getTime()) ? null : { d, dateOnly };
}
function clock(d) { return pad(d.getHours()) + ':' + pad(d.getMinutes()); }

// 列表/卡片：M月D日 HH:mm，跨年 yyyy年M月D日 HH:mm；缺失/不可解析显示 fallback（默认「—」）
function fmtList(v, fallback) {
  const p = parse(v);
  if (!p) return fallback == null ? '—' : fallback;
  const d = p.d;
  const head = (d.getFullYear() !== new Date().getFullYear() ? d.getFullYear() + '年' : '')
    + (d.getMonth() + 1) + '月' + d.getDate() + '日';
  return p.dateOnly ? head : head + ' ' + clock(d);
}
// 详情/记录：yyyy-MM-dd HH:mm（纯日期只到日）
function fmtDetail(v, fallback) {
  const p = parse(v);
  if (!p) return fallback == null ? '—' : fallback;
  const d = p.d;
  const head = d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
  return p.dateOnly ? head : head + ' ' + clock(d);
}
// 时间线：今日 HH:mm，非今日退回列表口径（带月日，跨年带年份）
function fmtTimeline(v, fallback) {
  const p = parse(v);
  if (!p) return fallback == null ? '—' : fallback;
  const now = new Date(), d = p.d;
  const today = d.getFullYear() === now.getFullYear()
    && d.getMonth() === now.getMonth() && d.getDate() === now.getDate();
  return today && !p.dateOnly ? clock(d) : fmtList(v, fallback);
}
// 自由文本（后端/医护文案，如准备清单 detail、消息 content、阶段说明）里内嵌的
// ISO 时间串（如「2026-11-25T23:00:00Z 前完成」）逐个换成本地详情口径
// 「yyyy-MM-dd HH:mm」，解析不了换「—」，绝不直出原始串；其余文字原样保留。
// 已是「yyyy-MM-dd HH:mm」的可读写法不匹配、不改动（幂等，可重复调用）。
const ISO_IN_TEXT = /\d{4}-\d{2}-\d{2}(?:T\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})?| \d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?)/g;
function fmtText(v) {
  if (v == null) return '';
  return String(v).replace(ISO_IN_TEXT, m => fmtDetail(m, '—'));
}
// 手术间：'3'→'3号手术间'，'3号'→'3号手术间'，已含「手术间」原样，缺失 ''
function fmtRoom(v) {
  const s = v == null ? '' : String(v).trim();
  if (!s) return '';
  if (s.indexOf('手术间') >= 0) return s;
  return /号$/.test(s) ? s + '手术间' : s + '号手术间';
}
// 计数：缺失「—」，0 照常显示 0
function fmtCount(v) {
  if (v == null || v === '' || isNaN(Number(v))) return '—';
  return String(Number(v));
}
// 角标封顶 99+
function fmtBadge(v) {
  const n = Number(v) || 0;
  return n > 99 ? '99+' : String(n);
}
// 疼痛分 x/10；缺失「—」
function fmtPain(v) {
  if (v == null || v === '' || isNaN(Number(v))) return '—';
  return Number(v) + '/10';
}
// 版本号「版本 x」（已带「版本」不重复）；缺失 ''
function fmtVersion(v) {
  const s = v == null ? '' : String(v).trim();
  if (!s) return '';
  return s.indexOf('版本') === 0 ? s : '版本 ' + s;
}
// 头像姓名首字；无姓名用 fallback（默认「患」）
function initial(name, fallback) {
  const s = String(name == null ? '' : name).trim();
  return (Array.from(s)[0] || fallback || '患');
}
function stageLabel(stage) {
  return { preop: '术前', day: '手术当天', postop: '术后', all: '全部' }[stage] || stage || '';
}
function messageTypeLabel(type) {
  return { schedule: '排班通知', schedule_change: '排班变更', change: '排班变更',
    progress: '进度更新', postop: '术后提醒', urgent: '重要提醒', info: '通知' }[type] || '通知';
}
module.exports = { fmtList, fmtDetail, fmtTimeline, fmtText, fmtRoom,
  fmtCount, fmtBadge, fmtPain, fmtVersion, initial,
  stageLabel, messageTypeLabel };
