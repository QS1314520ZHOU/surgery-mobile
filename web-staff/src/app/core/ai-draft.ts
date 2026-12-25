import { formatEmbeddedDates } from './format';

/**
 * 医护 AI 草稿共享处理：mode 标签、状态中文映射、counts/条目归一、复制。
 * 草稿仅供人工确认：不自动发送、不自动保存；字段可选兼容，缺失如实显示不推断。
 */

/** mode=llm 显示「AI生成」+ model，template 显示「模板生成」；未知/缺失不冒充 AI。 */
export function aiModeLabel(mode?: string | null): string {
  if (mode === 'llm') return 'AI生成';
  if (mode === 'template') return '模板生成';
  return '草稿';
}

export interface AiStatusInfo {
  label: string;
  kind: 'ok' | 'warn' | 'muted';
}

/** 核查要点 status 归一（与资料完整性口径一致并兼容常见取值）。 */
export function aiStatusInfo(status?: string | null): AiStatusInfo {
  const s = String(status ?? '').trim().toLowerCase();
  if (s === 'done') return { label: '已完成', kind: 'ok' };
  if (s === 'pending') return { label: '待处理', kind: 'warn' };
  if (s === 'unknown') return { label: '未知', kind: 'muted' };
  if (
    ['ok', 'complete', 'completed', 'ready', 'confirmed', 'pass', 'passed',
      '已齐全', '已完成', '已确认', '正常', '齐全'].includes(s)
  ) {
    return { label: '已齐全', kind: 'ok' };
  }
  if (['missing', 'lack', 'incomplete', 'absent', '缺项', '缺失', '未齐全', '未记录'].includes(s)) {
    return { label: '缺项', kind: 'warn' };
  }
  if (['warn', 'warning', 'attention', 'risk', 'high', '需关注', '异常', '待处理'].includes(s)) {
    return { label: '需关注', kind: 'warn' };
  }
  if (s && /[一-龥]/.test(s)) return { label: String(status), kind: 'muted' };
  return { label: '待确认', kind: 'muted' };
}

/** 排班冲突 type 中文映射（overlap/short_gap/missing_time），未知保留原文/占位。 */
export function aiIssueTypeLabel(type?: string | null): string {
  const t = String(type ?? '').trim();
  return (
    { overlap: '时间重叠', short_gap: '间隔过短', missing_time: '缺失计划时间' } as Record<string, string>
  )[t] || t || '冲突提示';
}

/** 任意值转展示文本：原始串中的日期时间统一格式化；对象/数组展开不直出 JSON。 */
export function aiValueText(v: unknown): string {
  if (v == null || v === '') return '未记录';
  if (typeof v === 'boolean') return v ? '是' : '否';
  if (Array.isArray(v)) {
    return v.map(aiValueText).filter((x) => x !== '未记录').join('、') || '未记录';
  }
  if (typeof v === 'object') {
    const o = v as Record<string, unknown>;
    const inner = o['value'] ?? o['count'] ?? o['text'];
    if (inner != null) return aiValueText(inner);
    const parts = Object.entries(o)
      .filter(([, val]) => val != null && val !== '')
      .map(([k, val]) => `${k}：${aiValueText(val)}`);
    return parts.join('；') || '未记录';
  }
  return formatEmbeddedDates(v);
}

const COUNT_LABELS: Record<string, string> = {
  total: '总数', pending: '待处理', pendingCount: '待处理', overdue: '已超时', overdueCount: '已超时',
  highPriority: '高优先级', highPriorityCount: '高优先级', tasks: '其他待办', taskCount: '待办',
  visits: '待访视', visitCount: '访视', visitPending: '待访视', handover: '待确认交接', handovers: '交接', handoverCount: '交接',
  handoverPending: '待确认交接', consult: '待回复咨询', consultCount: '咨询留言',
  consultPending: '待回复咨询', urgent: '急诊', urgentCount: '急诊', done: '已完成', completed: '已完成',
};

/** counts 兼容对象 / 数组两种形态，归一为 [{label, value}]；空返回 []。 */
export function aiCountsRows(counts: unknown): { label: string; value: string }[] {
  if (!counts) return [];
  if (Array.isArray(counts)) {
    return counts
      .map((c) => {
        if (c && typeof c === 'object') {
          const o = c as Record<string, unknown>;
          return {
            label: String(o['label'] || COUNT_LABELS[String(o['key'])] || o['key'] || '计数'),
            value: aiValueText(o['value'] ?? o['count']),
          };
        }
        return { label: '计数', value: aiValueText(c) };
      })
      .filter((r) => r.value !== '未记录');
  }
  if (typeof counts === 'object') {
    return Object.entries(counts as Record<string, unknown>)
      .filter(([, v]) => v != null && v !== '')
      .map(([k, v]) => ({ label: COUNT_LABELS[k] || k, value: aiValueText(v) }));
  }
  return [];
}

/** suggestions 兼容字符串 / 对象形态。 */
export function aiSuggestionText(s: unknown): string {
  if (s == null) return '';
  if (typeof s === 'string') return formatEmbeddedDates(s);
  if (typeof s === 'object') {
    const o = s as Record<string, unknown>;
    const main = String(o['text'] || o['title'] || o['suggestion'] || o['label'] || o['detail'] || '');
    const extra = main && o['detail'] && o['detail'] !== main ? `：${o['detail']}` : '';
    return formatEmbeddedDates(main + extra) || aiValueText(s);
  }
  return String(s);
}

/** 复制草稿（用户主动点击）；返回是否成功，失败由调用方如实提示。 */
export async function copyAiText(text: string): Promise<boolean> {
  const t = (text || '').trim();
  if (!t) return false;
  try {
    await navigator.clipboard.writeText(t);
    return true;
  } catch {
    // 非安全上下文等场景回退到临时 textarea 复制
    try {
      const ta = document.createElement('textarea');
      ta.value = t;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      const ok = document.execCommand('copy');
      document.body.removeChild(ta);
      return ok;
    } catch {
      return false;
    }
  }
}

/**
 * 访视整理结果跨页填入：仅内存暂存（不落存储），访视页消费后即清；不自动保存。
 */
let pendingVisitDraft: { operId: string; text: string } | null = null;

export function setPendingVisitDraft(operId: string, text: string): void {
  pendingVisitDraft = { operId, text };
}

export function takePendingVisitDraft(operId?: string): string {
  if (!pendingVisitDraft) return '';
  if (operId && pendingVisitDraft.operId !== operId) return '';
  const text = pendingVisitDraft.text;
  pendingVisitDraft = null;
  return text;
}

export function peekPendingVisitDraft(): { operId: string; text: string } | null {
  return pendingVisitDraft;
}
