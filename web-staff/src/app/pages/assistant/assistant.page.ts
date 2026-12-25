import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService, KnowledgeEntry, KnowledgeItem, StatsQueryData, WorkSummaryData } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-assistant',
  imports: [DatePipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './assistant.page.html',
  styleUrl: './assistant.page.scss'
})
export class AssistantPage implements OnInit {
  private http = inject(HttpClient);
  private api = inject(ApiService);
  question = '';
  busy = false;
  messages: { role: 'user' | 'assistant'; text: string; mode?: string; model?: string; sources?: { title: string; version?: string; updatedAt?: string }[] }[] = [];

  // 院内知识检索：只检索审核资料条目，不生成医疗结论
  knowledgeQuery = '';
  knowledgeLoading = false;
  knowledgeError = '';
  knowledgeSearched = false;
  knowledgeResults: KnowledgeItem[] = [];
  private knowledgeSeq = 0;

  ask(value: string) {
    const q = value.trim();
    if (!q || this.busy || q.length > 300) return;
    this.messages.push({ role: 'user', text: q });
    this.question = '';
    this.busy = true;
    this.http.post<{code: number; message: string; data: {mode: string; model?: string; answer: string; sources?: { title: string; version?: string; updatedAt?: string }[]}}>(
      '/api/app-help', { question: q, role: 'staff' }
    ).subscribe({
      next: r => {
        this.busy = false;
        this.messages.push({
          role: 'assistant',
          text: r.code === 0 ? r.data.answer : r.message,
          mode: r.code === 0 ? r.data.mode : 'error',
          model: r.code === 0 ? r.data.model : undefined,
          sources: r.code === 0 ? r.data.sources : undefined,
        });
      },
      error: () => {
        this.busy = false;
        this.messages.push({role: 'assistant', text: '服务暂不可用，请稍后重试。', mode: 'error'});
      }
    });
  }

  searchKnowledge(value?: string): void {
    const q = (value ?? this.knowledgeQuery).trim();
    if (!q || this.knowledgeLoading) return;
    this.knowledgeQuery = q;
    const seq = ++this.knowledgeSeq;
    this.knowledgeLoading = true;
    this.knowledgeError = '';
    this.knowledgeSearched = true;
    this.api.knowledgeSearch(q).subscribe({
      next: (res) => {
        if (seq !== this.knowledgeSeq) return;
        this.knowledgeLoading = false;
        if (res.code === 0) this.knowledgeResults = res.data.list || [];
        else {
          this.knowledgeResults = [];
          this.knowledgeError = res.message || '检索失败，请重试';
        }
      },
      error: (err) => {
        if (seq !== this.knowledgeSeq) return;
        this.knowledgeLoading = false;
        this.knowledgeResults = [];
        this.knowledgeError = err?.error?.message || '检索失败，请检查网络后重试';
      },
    });
  }

  // ---- 知识库管理：条目列表/新建/审核；种子条目只读 ----
  readonly entryFilters: { value: string; label: string }[] = [
    { value: 'all', label: '全部' },
    { value: 'pending', label: '待审核' },
    { value: 'approved', label: '已审核' },
    { value: 'returned', label: '已退回' },
  ];
  entryFilter = 'all';
  entries: KnowledgeEntry[] = [];
  entriesLoading = true;
  entriesError = '';
  entryFeedback = '';
  reviewingId = '';
  reviewComments: Record<string, string> = {};
  creatingEntry = false;
  newEntry = { title: '', body: '', stage: 'preop', source: '' };
  private entriesSeq = 0;

  // A03 今日工作汇总 / A04 自然语言统计（模板与固定指标映射）
  workSummary: WorkSummaryData | null = null;
  summaryLoading = true;
  summaryError = '';
  statsQuestion = '';
  statsQuerying = false;
  statsAnswer: StatsQueryData | null = null;
  statsQueryError = '';

  ngOnInit(): void {
    this.loadEntries();
    this.loadWorkSummary();
  }

  loadWorkSummary(): void {
    this.summaryLoading = true;
    this.summaryError = '';
    this.api.workSummary().subscribe({
      next: (res) => {
        this.summaryLoading = false;
        if (res.code === 0) this.workSummary = res.data;
        else this.summaryError = res.message || '工作汇总加载失败';
      },
      error: (err) => {
        this.summaryLoading = false;
        this.summaryError = err?.error?.message || '工作汇总加载失败，请重试';
      },
    });
  }

  summaryLink(entry: string): string {
    return { tasks: '/notifications', consult: '/consult-messages',
      visits: '/visits', handover: '/handover' }[entry] || '/notifications';
  }

  queryStats(example?: string): void {
    const q = (example ?? this.statsQuestion).trim();
    if (!q || this.statsQuerying) return;
    this.statsQuestion = q;
    this.statsQuerying = true;
    this.statsQueryError = '';
    this.statsAnswer = null;
    this.api.statsQuery(q).subscribe({
      next: (res) => {
        this.statsQuerying = false;
        if (res.code === 0) this.statsAnswer = res.data;
        else this.statsQueryError = res.message || '查询失败，请重试';
      },
      error: (err) => {
        this.statsQuerying = false;
        this.statsQueryError = err?.error?.message || '查询失败，请检查网络后重试';
      },
    });
  }

  statsConditionText(a: StatsQueryData): string {
    const c = a.conditions || {};
    return `指标 ${a.matchedKeyword || c.metricKey || ''} · 近${c.days ?? a.days ?? ''}天 · 科室 ${c.dept || '全部'}` +
      (a.deptMatched === false ? '（未匹配到该科室）' : '');
  }

  statsResultLines(a: StatsQueryData): string[] {
    const r = a.result;
    const rate = (v: unknown) => typeof v === 'number'
      ? `${(v <= 1 ? v * 100 : v).toFixed(1)}%` : '—';
    if (Array.isArray(r)) {
      if (!r.length) return ['该条件下暂无数据'];
      return r.map((row) => {
        const o = row as Record<string, unknown>;
        if (o['dept'] != null) return `${o['dept']}：${o['count'] ?? 0} 台`;
        if (o['reason'] != null) return `${o['reason']}：${o['count'] ?? 0} 台 · ${rate(o['rate'])}`;
        if (o['room'] != null) return `${o['room']}：${o['count'] ?? 0} 台` +
          (o['avgTurnoverMinutes'] == null ? '，周转样本不足'
            : `，平均周转 ${o['avgTurnoverMinutes']} 分钟`);
        return JSON.stringify(row);
      });
    }
    if (r && typeof r === 'object') {
      const o = r as Record<string, unknown>;
      const lines: string[] = [];
      if (o['label']) lines.push(`${o['label']}：${rate(o['rate'])}` +
        (o['denominator'] != null ? `（${o['numerator'] ?? 0}/${o['denominator']}）` : ''));
      if (o['definition']) lines.push(`口径：${o['definition']}`);
      return lines.length ? lines : [JSON.stringify(r)];
    }
    return [r == null ? '暂无结果' : String(r)];
  }

  loadEntries(): void {
    const seq = ++this.entriesSeq;
    this.entriesLoading = true;
    this.entriesError = '';
    this.api.knowledgeEntries(this.entryFilter).subscribe({
      next: (res) => {
        if (seq !== this.entriesSeq) return;
        this.entriesLoading = false;
        if (res.code === 0) this.entries = res.data.list || [];
        else {
          this.entries = [];
          this.entriesError = res.message || '知识条目加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.entriesSeq) return;
        this.entriesLoading = false;
        this.entriesError = err?.error?.message || '知识条目加载失败，请检查网络后重试';
      },
    });
  }

  setEntryFilter(value: string): void {
    if (this.entryFilter === value) return;
    this.entryFilter = value;
    this.loadEntries();
  }

  isSeedEntry(e: KnowledgeEntry): boolean {
    return !!e.seed || !!e.readonly || /种子|系统内置/.test(e.source || '');
  }

  entryStatus(e: KnowledgeEntry): 'pending' | 'reviewed' | 'returned' {
    const s = (e.status || '').toLowerCase();
    if (['reviewed', 'approved', 'published', '已审核'].includes(s) || e.reviewed) return 'reviewed';
    if (['returned', 'rejected', '已退回'].includes(s)) return 'returned';
    return 'pending';
  }

  entryStatusLabel(e: KnowledgeEntry): string {
    return { pending: '待审核', reviewed: '已审核', returned: '已退回' }[this.entryStatus(e)];
  }

  createEntry(): void {
    if (this.creatingEntry) return;
    const title = this.newEntry.title.trim();
    const body = this.newEntry.body.trim();
    this.entriesError = '';
    this.entryFeedback = '';
    if (!title || !body) {
      this.entriesError = '请填写条目标题和正文。';
      return;
    }
    this.creatingEntry = true;
    this.api.createKnowledgeEntry({
      title,
      body,
      stage: this.newEntry.stage || undefined,
      source: this.newEntry.source.trim() || undefined,
    }).subscribe({
      next: (res) => {
        this.creatingEntry = false;
        if (res.code === 0) {
          this.newEntry = { title: '', body: '', stage: 'preop', source: '' };
          this.entryFeedback = '条目已新建，待审核后进入知识检索。';
          this.loadEntries();
        } else {
          this.entriesError = res.message || '新建条目失败，请重试';
        }
      },
      error: (err) => {
        this.creatingEntry = false;
        this.entriesError = err?.error?.message || '新建条目失败，请重试';
      },
    });
  }

  reviewEntry(e: KnowledgeEntry, result: 'reviewed' | 'returned'): void {
    if (this.reviewingId || this.isSeedEntry(e)) return;
    const comment = (this.reviewComments[e.id] || '').trim();
    if (result === 'returned' && !comment) {
      this.entriesError = '退回时请填写审核意见。';
      return;
    }
    this.reviewingId = e.id;
    this.entriesError = '';
    this.entryFeedback = '';
    this.api.reviewKnowledgeEntry(e.id, result === 'reviewed' ? 'approved' : result, comment || undefined).subscribe({
      next: (res) => {
        this.reviewingId = '';
        if (res.code === 0) {
          e.status = result;
          e.reviewed = result === 'reviewed';
          e.reviewComment = comment || e.reviewComment;
          this.entryFeedback = result === 'reviewed' ? '条目已审核通过。' : '条目已退回。';
          if (this.entryFilter !== 'all') this.loadEntries();
        } else {
          this.entriesError = res.message || '审核失败，请重试';
        }
      },
      error: (err) => {
        this.reviewingId = '';
        this.entriesError = err?.error?.message || '审核失败，请重试';
      },
    });
  }

  stageLabel(stage?: string): string {
    switch (stage) {
      case 'preop': return '术前';
      case 'day': return '手术当天';
      case 'postop': return '术后';
      default: return stage || '';
    }
  }
}
