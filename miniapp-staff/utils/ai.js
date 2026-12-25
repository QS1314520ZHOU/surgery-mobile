// 医护 AI 草稿共享处理：mode 标签、状态中文映射、counts/条目归一、复制。
// 草稿仅供人工确认：不自动发送、不自动保存；字段可选兼容，缺失如实显示不推断。
const fmt = require('./format');

// mode=llm 显示「AI生成」+ model，template 显示「模板生成」；未知/缺失不冒充 AI。
function modeLabel(mode) {
  if (mode === 'llm') return 'AI生成';
  if (mode === 'template') return '模板生成';
  return '草稿';
}
function modeTagClass(mode) { return mode === 'llm' ? 'mint' : 'grey'; }

// 核查要点 status 归一（与资料完整性口径一致并兼容常见取值）
function statusInfo(status) {
  const s = String(status == null ? '' : status).trim().toLowerCase();
  if (s === 'done') return { label: '已完成', tagClass: 'mint' };
  if (s === 'pending') return { label: '待处理', tagClass: 'amber' };
  if (s === 'unknown') return { label: '未知', tagClass: 'grey' };
  if (['ok', 'complete', 'completed', 'ready', 'confirmed', 'pass', 'passed',
    '已齐全', '已完成', '已确认', '正常', '齐全'].includes(s)) return { label: '已齐全', tagClass: 'mint' };
  if (['missing', 'lack', 'incomplete', 'absent', '缺项', '缺失', '未齐全', '未记录'].includes(s)) {
    return { label: '缺项', tagClass: 'amber' };
  }
  if (['warn', 'warning', 'attention', 'risk', 'high', '需关注', '异常', '待处理'].includes(s)) {
    return { label: '需关注', tagClass: 'amber' };
  }
  if (s && /[一-龥]/.test(s)) return { label: String(status), tagClass: 'grey' };
  return { label: '待确认', tagClass: 'grey' };
}

// 排班冲突 type 中文映射（overlap/short_gap/missing_time），未知保留原文/占位
function issueTypeLabel(type) {
  const t = String(type == null ? '' : type).trim();
  return { overlap: '时间重叠', short_gap: '间隔过短', missing_time: '缺失计划时间' }[t] || t || '冲突提示';
}

// 任意值转展示文本：原始串中的日期时间统一格式化；对象/数组展开不直出 JSON。
function valueText(v) {
  if (v == null || v === '') return '未记录';
  if (typeof v === 'boolean') return v ? '是' : '否';
  if (Array.isArray(v)) return v.map(valueText).filter(x => x !== '未记录').join('、') || '未记录';
  if (typeof v === 'object') {
    const inner = v.value != null ? v.value : v.count != null ? v.count : v.text != null ? v.text : null;
    if (inner != null) return valueText(inner);
    const parts = Object.keys(v).filter(k => v[k] != null && v[k] !== '')
      .map(k => k + '：' + valueText(v[k]));
    return parts.join('；') || '未记录';
  }
  return fmt.fmtEmbeddedTime(String(v));
}

const COUNT_LABELS = {
  total: '总数', pending: '待处理', pendingCount: '待处理', overdue: '已超时', overdueCount: '已超时',
  highPriority: '高优先级', highPriorityCount: '高优先级', tasks: '其他待办', taskCount: '待办',
  visits: '待访视', visitCount: '访视', visitPending: '待访视', handover: '待确认交接', handovers: '交接', handoverCount: '交接',
  handoverPending: '待确认交接', consult: '待回复咨询', consultCount: '咨询留言',
  consultPending: '待回复咨询', urgent: '急诊', urgentCount: '急诊', done: '已完成', completed: '已完成'
};
// counts 兼容对象 / 数组两种形态，归一为 [{label, value}]；空返回 []。
function countsRows(counts) {
  if (!counts) return [];
  if (Array.isArray(counts)) {
    return counts.map(c => {
      if (c && typeof c === 'object') {
        return { label: c.label || COUNT_LABELS[c.key] || c.key || '计数',
          value: valueText(c.value != null ? c.value : c.count) };
      }
      return { label: '计数', value: valueText(c) };
    }).filter(r => r.value !== '未记录');
  }
  if (typeof counts === 'object') {
    return Object.keys(counts).filter(k => counts[k] != null && counts[k] !== '')
      .map(k => ({ label: COUNT_LABELS[k] || k, value: valueText(counts[k]) }));
  }
  return [];
}

// suggestions 兼容字符串 / 对象形态
function suggestionText(s) {
  if (s == null) return '';
  if (typeof s === 'string') return fmt.fmtEmbeddedTime(s);
  if (typeof s === 'object') {
    const main = s.text || s.title || s.suggestion || s.label || s.detail || '';
    const extra = main && s.detail && s.detail !== main ? '：' + s.detail : '';
    return fmt.fmtEmbeddedTime(String(main) + extra) || valueText(s);
  }
  return String(s);
}

// 复制草稿（用户主动点击）；失败如实提示，不假装成功。
function copyText(text, doneTitle) {
  const t = String(text || '').trim();
  if (!t) { wx.showToast({ title: '暂无可复制内容', icon: 'none', duration: 2500 }); return; }
  wx.setClipboardData({
    data: t,
    success: () => wx.showToast({ title: doneTitle || '已复制', icon: 'none', duration: 2000 }),
    fail: () => wx.showToast({ title: '复制失败，请长按文本手动复制', icon: 'none', duration: 2500 })
  });
}

// 访视整理结果跨页填入：仅内存暂存（不落存储），访视页消费后即清；不自动保存。
// 暂存 10 分钟过期：跳转失败/患者不在访视列表时不留陈旧草稿日后突然填入。
const PENDING_VISIT_TTL = 10 * 60 * 1000;
let pendingVisitDraft = null;
function setPendingVisitDraft(operId, text) {
  pendingVisitDraft = { operId, text, expiresAt: Date.now() + PENDING_VISIT_TTL };
}
function clearPendingVisitDraft() { pendingVisitDraft = null; }
function takePendingVisitDraft(operId) {
  const pending = peekPendingVisitDraft();
  if (!pending) return '';
  if (operId && pending.operId !== operId) return '';
  pendingVisitDraft = null;
  return pending.text;
}
function peekPendingVisitDraft() {
  if (pendingVisitDraft && Date.now() > pendingVisitDraft.expiresAt) pendingVisitDraft = null;
  return pendingVisitDraft;
}

module.exports = {
  modeLabel, modeTagClass, statusInfo, issueTypeLabel, valueText, countsRows, suggestionText, copyText,
  setPendingVisitDraft, takePendingVisitDraft, peekPendingVisitDraft, clearPendingVisitDraft
};
