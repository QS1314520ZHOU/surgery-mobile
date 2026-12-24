// 时间与文案格式化（字段可选兼容，缺失显示占位不推断）
function pad(n) { return n < 10 ? '0' + n : '' + n; }
function parse(v) {
  if (v == null || v === '') return null;
  if (v instanceof Date) return isNaN(v.getTime()) ? null : v;
  if (typeof v === 'number') { const d = new Date(v); return isNaN(d.getTime()) ? null : d; }
  const s = String(v);
  // ISO / 空格分隔
  const d = new Date(s.includes('T') ? s : s.replace(' ', 'T'));
  if (!isNaN(d.getTime())) return d;
  // 兜底：原样再试
  const d2 = new Date(s);
  return isNaN(d2.getTime()) ? null : d2;
}
function fmtTime(v) {
  const d = parse(v);
  if (!d) return v ? String(v) : '待定';
  return (d.getMonth() + 1) + '月' + d.getDate() + '日 ' + pad(d.getHours()) + ':' + pad(d.getMinutes());
}
function fmtClock(v) {
  const d = parse(v);
  if (!d) return v ? String(v) : '待定';
  return pad(d.getHours()) + ':' + pad(d.getMinutes());
}
function fmtDate(v) {
  const d = parse(v);
  if (!d) return v ? String(v) : '待定';
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
}
function todayStr() { return fmtDate(new Date()); }
function orDash(v) { return v == null || v === '' ? '未记录' : String(v); }
// rate 兼容 0-1 与百分比；分母为 0 时后端返回 null，不画假率
function fmtRate(rate) {
  if (rate == null || rate === '' || isNaN(Number(rate))) return '—';
  const n = Number(rate);
  return (n <= 1 ? n * 100 : n).toFixed(1).replace(/\.0$/, '') + '%';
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
  parse, fmtTime, fmtClock, fmtDate, todayStr, orDash, fmtRate,
  stageLabel, sexLabel, taskStatusLabel, reviewStatusLabel, qualityStatusLabel
};
