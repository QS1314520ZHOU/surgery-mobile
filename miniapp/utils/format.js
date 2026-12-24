// 时间与文案格式化（字段可选兼容，缺失显示占位不推断）
function pad(n) { return n < 10 ? '0' + n : '' + n; }
function parse(v) {
  if (!v) return null;
  if (v instanceof Date) return isNaN(v.getTime()) ? null : v;
  const s = String(v);
  const d = new Date(s.includes('T') ? s : s.replace(' ', 'T'));
  if (!isNaN(d.getTime())) return d;
  const d2 = new Date(s);
  return isNaN(d2.getTime()) ? null : d2;
}
function fmtTime(v) {
  const d = parse(v);
  if (!d) return v ? String(v) : '待定';
  return (d.getMonth() + 1) + '月' + d.getDate() + '日 ' + pad(d.getHours()) + ':' + pad(d.getMinutes());
}
function fmtDate(v) {
  const d = parse(v);
  if (!d) return v ? String(v) : '待定';
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
}
function stageLabel(stage) {
  return { preop: '术前', day: '手术当天', postop: '术后', all: '全部' }[stage] || stage || '';
}
function messageTypeLabel(type) {
  return { schedule: '排班通知', schedule_change: '排班变更', change: '排班变更',
    progress: '进度更新', postop: '术后提醒', urgent: '重要提醒', info: '通知' }[type] || '通知';
}
module.exports = { fmtTime, fmtDate, stageLabel, messageTypeLabel };
