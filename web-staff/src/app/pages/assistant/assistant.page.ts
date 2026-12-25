import { Component, OnInit, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService, KnowledgeEntry, KnowledgeItem, StatsQueryData, WorkSummaryData } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { DayLabelPipe, DetailDatePipe, EmbeddedDatePipe, VersionLabelPipe, formatDetailDate, formatEmbeddedDates, formatPeriodText, lengthError, parseDateValue, percentLabel, roomLabel, turnoverLabel } from '../../core/format';
import { cacheGet, cacheSet } from '../../core/page-cache';

@Component({
  selector: 'app-assistant',
  imports: [DayLabelPipe, DetailDatePipe, EmbeddedDatePipe, VersionLabelPipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './assistant.page.html',
  styleUrl: './assistant.page.scss'
})
export class AssistantPage implements OnInit {
  private http = inject(HttpClient);
  private api = inject(ApiService);
  /** AI 功能总览入口：跳转各业务页生成草稿，人工确认，不自动发送/保存。 */
  readonly aiEntries: { title: string; desc: string; link: string; query?: Record<string, string>; icon: string; tone: string }[] = [
    { title: '术前核查要点', desc: '先选患者，进入详情后定位到核查要点生成', link: '/patients', query: { ai: 'checklist' }, icon: 'check', tone: 'tone-green' },
    { title: '交接草稿', desc: '在交接班页生成，填入表单后人工发出', link: '/handover', icon: 'swap', tone: 'tone-amber' },
    { title: '咨询回复草稿', desc: '在咨询留言页逐条生成，编辑后手动发送', link: '/consult-messages', icon: 'message', tone: 'tone-blue' },
    { title: '质控分析草稿', desc: '在质控看板按周期生成，可复制', link: '/stats', icon: 'chart', tone: 'tone-violet' },
    { title: '访视记录整理', desc: '先选患者，进入详情后定位到访视整理', link: '/patients', query: { ai: 'visit' }, icon: 'clipboard', tone: 'tone-green' },
    { title: '排班冲突解释', desc: '在排班页按日期生成，人工核对为准', link: '/schedule', icon: 'calendar', tone: 'tone-blue' },
  ];
  question = '';
  busy = false;
  askError = '';
  private askSeq = 0;
  messages: { role: 'user' | 'assistant'; text: string; mode?: string; model?: string; sources?: { title: string; version?: string; updatedAt?: string }[] }[] = [];

  // 院内知识检索：只检索审核资料条目，不生成医疗结论
  knowledgeQuery = '';
  knowledgeLoading = false;
  knowledgeError = '';
  knowledgeSearched = false;
  knowledgeResults: KnowledgeItem[] = [];
  private knowledgeSeq = 0;

  ask(value: string) {
    const over = lengthError(value, 300, '功能问题');
    if (over) { this.askError = over; return; }
    const q = value.trim();
    if (!q) { this.askError = '请输入功能问题。'; return; }
    if (this.busy) return;
    this.askError = '';
    const seq = ++this.askSeq;
    this.messages.push({ role: 'user', text: q });
    this.question = '';
    this.busy = true;
    this.http.post<{code: number; message: string; data: {mode: string; model?: string; answer: string; sources?: { title: string; version?: string; updatedAt?: string }[]}}>(
      '/api/app-help', { question: q, role: 'staff' }
    ).subscribe({
      next: r => {
        if (seq !== this.askSeq) return;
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
        if (seq !== this.askSeq) return;
        this.busy = false;
        this.messages.push({role: 'assistant', text: '服务暂不可用，请稍后重试。', mode: 'error'});
      }
    });
  }

  searchKnowledge(value?: string): void {
    const over = lengthError(value ?? this.knowledgeQuery, 100, '知识检索关键词');
    if (over) { this.knowledgeError = over; return; }
    const q = (value ?? this.knowledgeQuery).trim();
    if (!q) { this.knowledgeError = '请输入知识检索关键词。'; return; }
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
        else this.knowledgeError = res.message || '检索失败，请重试';
      },
      error: (err) => {
        if (seq !== this.knowledgeSeq) return;
        this.knowledgeLoading = false;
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
  reviewInvalidId = '';
  invalidField = '';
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
  private summarySeq = 0;
  private statsSeq = 0;

  ngOnInit(): void {
    const cachedEntries = cacheGet<KnowledgeEntry[]>(`assistant-entries:${this.entryFilter}`);
    if (cachedEntries) this.entries = cachedEntries;
    const cachedSummary = cacheGet<WorkSummaryData>('assistant-summary');
    if (cachedSummary) this.workSummary = cachedSummary;
    this.loadEntries();
    this.loadWorkSummary();
  }

  loadWorkSummary(): void {
    const seq = ++this.summarySeq;
    this.summaryLoading = true;
    this.summaryError = '';
    this.api.workSummary().subscribe({
      next: (res) => {
        if (seq !== this.summarySeq) return;
        this.summaryLoading = false;
        if (res.code === 0) { this.workSummary = res.data; cacheSet('assistant-summary', this.workSummary); }
        else this.summaryError = res.message || '工作汇总加载失败';
      },
      error: (err) => {
        if (seq !== this.summarySeq) return;
        this.summaryLoading = false;
        this.summaryError = err?.error?.message || '工作汇总加载失败，请重试';
      },
    });
  }

  countLabel(v: unknown): string {
    return typeof v === 'number' && Number.isFinite(v) ? String(v) : '—';
  }

  summaryLink(entry: string): string {
    return { tasks: '/notifications', consult: '/consult-messages',
      visits: '/visits', handover: '/handover' }[entry] || '/notifications';
  }

  queryStats(example?: string): void {
    const over = lengthError(example ?? this.statsQuestion, 100, '统计问题');
    if (over) { this.statsQueryError = over; return; }
    const q = (example ?? this.statsQuestion).trim();
    if (!q) { this.statsQueryError = '请输入统计问题。'; return; }
    this.statsQuestion = q;
    const seq = ++this.statsSeq;
    this.statsQuerying = true;
    this.statsQueryError = '';
    this.api.statsQuery(q).subscribe({
      next: (res) => {
        if (seq !== this.statsSeq) return;
        this.statsQuerying = false;
        if (res.code === 0) this.statsAnswer = res.data;
        else this.statsQueryError = res.message || '查询失败，请重试';
      },
      error: (err) => {
        if (seq !== this.statsSeq) return;
        this.statsQuerying = false;
        this.statsQueryError = err?.error?.message || '查询失败，请检查网络后重试';
      },
    });
  }

  periodText(period?: string): string {
    return formatPeriodText(period);
  }

  statsConditionText(a: StatsQueryData): string {
    const c = a.conditions || {};
    return `指标 ${a.matchedKeyword || c.metricKey || ''} · 近${c.days ?? a.days ?? ''}天 · 科室 ${c.dept || '全部'}` +
      (a.deptMatched === false ? '（未匹配到该科室）' : '');
  }

  statsResultLines(a: StatsQueryData): string[] {
    const r = a.result;
    const rate = (v: unknown) => percentLabel(v);
    const unknownRow = (o: Record<string, unknown>): string =>
      Object.entries(o).map(([k, v]) => {
        if (v == null) return `${k}：—`;
        if (/rate|percent/i.test(k)) return `${k}：${rate(v)}`;
        if (/room/i.test(k)) return `${k}：${roomLabel(v)}`;
        if (/turnover|minutes/i.test(k)) return `${k}：${turnoverLabel(v)}`;
        if (/date|time|at$/i.test(k) || parseDateValue(v)) return `${k}：${formatDetailDate(v)}`;
        return `${k}：${formatEmbeddedDates(v)}`;
      }).join(' · ');
    if (Array.isArray(r)) {
      if (!r.length) return ['该条件下暂无数据'];
      return r.map((row) => {
        const o = row as Record<string, unknown>;
        if (o['dept'] != null) return `${o['dept']}：${o['count'] ?? '—'} 台`;
        if (o['reason'] != null) return `${o['reason']}：${o['count'] ?? '—'} 台 · ${rate(o['rate'])}`;
        if (o['room'] != null) return `${roomLabel(o['room'])}：${o['count'] ?? '—'} 台` +
          (o['avgTurnoverMinutes'] == null ? '，周转样本不足'
            : `，平均周转 ${turnoverLabel(o['avgTurnoverMinutes'])}`);
        return unknownRow(o);
      });
    }
    if (r && typeof r === 'object') {
      const o = r as Record<string, unknown>;
      const lines: string[] = [];
      if (o['label']) lines.push(`${formatEmbeddedDates(o['label'])}：${rate(o['rate'])}` +
        (o['denominator'] != null ? `（${o['numerator'] ?? '—'}/${o['denominator']}）` : ''));
      if (o['definition']) lines.push(`口径：${formatEmbeddedDates(o['definition'])}`);
      return lines.length ? lines : [unknownRow(o)];
    }
    return [r == null ? '暂无结果' : formatEmbeddedDates(r)];
  }

  loadEntries(): void {
    const seq = ++this.entriesSeq;
    const cached = cacheGet<KnowledgeEntry[]>(`assistant-entries:${this.entryFilter}`);
    if (cached) this.entries = cached;
    this.entriesLoading = true;
    this.entriesError = '';
    this.api.knowledgeEntries(this.entryFilter).subscribe({
      next: (res) => {
        if (seq !== this.entriesSeq) return;
        this.entriesLoading = false;
        if (res.code === 0) {
          this.entries = res.data.list || [];
          cacheSet(`assistant-entries:${this.entryFilter}`, this.entries);
        } else this.entriesError = res.message || '知识条目加载失败';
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
    const checks: [string, string, number, string][] = [
      ['title', this.newEntry.title, 120, '条目标题'],
      ['source', this.newEntry.source, 80, '条目来源'],
      ['body', this.newEntry.body, 4000, '条目正文'],
    ];
    for (const [field, value, max, label] of checks) {
      const over = lengthError(value, max, label);
      if (over) { this.invalidField = field; this.entriesError = over; return; }
    }
    this.invalidField = '';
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
    const over = lengthError(this.reviewComments[e.id], 500, '审核意见');
    if (over) { this.reviewInvalidId = e.id; this.entriesError = over; return; }
    const comment = (this.reviewComments[e.id] || '').trim();
    if (result === 'returned' && !comment) {
      this.reviewInvalidId = e.id;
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
