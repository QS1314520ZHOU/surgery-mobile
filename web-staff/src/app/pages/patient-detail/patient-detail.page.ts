import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import {
  ApiService,
  CheckItem,
  PatientDetail,
  SummaryDraftSource,
  CompletenessData,
  PreopQuestionnaire,
  PrepPublishData, PrepPublishVersion,
  PrepPublishItem,
  QuestionnaireAnswer,
  TimelineNode,
  StructuredDoc,
} from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { DetailDatePipe, EmbeddedDatePipe, InitialLabelPipe, RoomLabelPipe, VersionLabelPipe, formatDetailDate, formatEmbeddedDates, lengthError, painLabel, parseDateValue, percentLabel, roomLabel, versionLabel } from '../../core/format';
import { cacheGet, cacheSet } from '../../core/page-cache';
import {
  aiModeLabel, aiStatusInfo, aiValueText, copyAiText, setPendingVisitDraft,
} from '../../core/ai-draft';

interface AiCheckView {
  key: string;
  label: string;
  detail: string;
  source: string;
  statusLabel: string;
  statusKind: 'ok' | 'warn' | 'muted';
  checked: boolean;
}

@Component({
  selector: 'app-patient-detail',
  imports: [DetailDatePipe, EmbeddedDatePipe, InitialLabelPipe, RoomLabelPipe, VersionLabelPipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './patient-detail.page.html',
  styleUrl: './patient-detail.page.scss',
})
export class PatientDetailPage implements OnInit, OnDestroy {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);

  operId = '';
  detail: PatientDetail | null = null;
  loading = true;
  error = '';

  docType = '';
  doc: StructuredDoc | null = null;
  docLoading = false;
  docError = '';
  private docSeq = 0;

  checks: CheckItem[] = [];
  checksLoading = true;
  checksError = '';
  checkError = '';
  savingChecks = new Set<string>();

  // 摘要草稿：生成后可编辑，保存前不视为正式记录
  summaryContent = '';
  aiDraft = '';
  aiMode = '';
  aiModel = '';
  summarySources: SummaryDraftSource[] = [];
  sourceHint = '';
  summaryDisclaimer = '';
  summaryGeneratedAt = '';
  summarySavedBy = '';
  summarySavedAt = '';
  summaryStatus = '';
  summaryLoading = true;
  summaryGenerating = false;
  summarySaving = false;
  summaryError = '';
  summaryFeedback = '';
  summaryReviewStatus = '';
  summaryReviewComment = '';
  summaryReviewedBy = '';
  summaryReviewedAt = '';
  summaryReviewDraft = '';
  summaryReviewing = '';
  summaryInvalid = false;
  summaryReviewInvalid = false;
  reviewInvalid = false;
  prepInvalidIndex = -1;
  prepInvalidDetailIndex = -1;
  private detailSeq = 0;
  private checksSeq = 0;
  private summarySeq = 0;
  private completenessSeq = 0;
  private questionnaireSeq = 0;
  private prepSeq = 0;

  // 资料完整性 / 术前问卷审核 / 准备事项发布（失败不阻断详情）
  completeness: CompletenessData | null = null;
  completenessLoading = true;
  completenessError = '';

  questionnaire: PreopQuestionnaire | null = null;
  questionnaireLoading = true;
  questionnaireError = '';
  reviewComment = '';
  reviewing = '';
  reviewError = '';
  reviewFeedback = '';

  prepItems: PrepPublishItem[] = [{ title: '', detail: '' }];
  prepPublished: PrepPublishData | null = null;
  prepLoading = true;
  prepPublishing = false;
  prepError = '';
  prepFeedback = '';

  // AI 草稿：术前核查要点（勾选仅本地态）/ 访视记录整理（不自动保存）
  aiCheck: {
    title: string; mode: string; model: string; note: string;
    items: AiCheckView[]; draft: string;
  } | null = null;
  aiCheckBusy = false;
  aiCheckError = '';
  aiCheckFeedback = '';
  aiVisitInput = '';
  aiVisit: {
    operId: string;
    mode: string; model: string; note: string;
    entries: { label: string; value: string }[]; draft: string;
  } | null = null;
  /** 助手页 AI 总览带入的目标区块，详情加载后定位一次。 */
  private aiTarget = '';
  private aiTargetScrolled = false;
  aiVisitBusy = false;
  aiVisitError = '';
  aiVisitFeedback = '';
  aiVisitInvalid = false;

  readonly checkItems = [
    '身份/腕带核对',
    '禁食禁饮确认',
    '过敏史复核',
    '麻醉方式知情',
    '术前用药确认',
    '设备与抢救车就绪',
  ];

  readonly docTypes = [
    { key: 'mazuiDan', label: '麻醉单' },
    { key: 'shuQianDan', label: '术前单' },
    { key: 'fuSuDan', label: '复苏单' },
    { key: 'shuHouZhenTongPeiFang', label: '术后镇痛' },
  ];

  private flashTimer: ReturnType<typeof setTimeout> | null = null;

  ngOnDestroy(): void {
    if (this.flashTimer) clearTimeout(this.flashTimer);
  }

  ngOnInit(): void {
    this.operId = this.route.snapshot.paramMap.get('operId') || '';
    const ai = this.route.snapshot.queryParamMap.get('ai');
    this.aiTarget = ai === 'checklist' || ai === 'visit' ? ai : '';
    const cached = cacheGet<{
      detail: PatientDetail | null; checks: CheckItem[]; completeness: CompletenessData | null;
      questionnaire: PreopQuestionnaire | null; prepPublished: PrepPublishData | null;
      summaryContent: string; summarySavedBy: string; summarySavedAt: string;
    }>(`patient-detail:${this.operId}`);
    if (cached) {
      this.detail = cached.detail; this.checks = cached.checks;
      this.completeness = cached.completeness; this.questionnaire = cached.questionnaire;
      this.prepPublished = cached.prepPublished; this.summaryContent = cached.summaryContent;
      this.summarySavedBy = cached.summarySavedBy; this.summarySavedAt = cached.summarySavedAt;
    }
    this.load();
    this.loadChecks();
    this.loadSummaryDraft();
    this.loadCompleteness();
    this.loadQuestionnaire();
    this.loadPrepPublish();
    if (this.detail) this.scrollAiTarget();
  }

  /** 从助手页 AI 总览进入时定位到对应 AI 区块（详情渲染后执行一次）。 */
  private scrollAiTarget(): void {
    if (!this.aiTarget || this.aiTargetScrolled) return;
    const id = this.aiTarget === 'checklist' ? 'detail-ai-checklist' : 'detail-ai-visit';
    setTimeout(() => {
      const el = document.getElementById(id);
      if (!el) return;
      this.aiTargetScrolled = true;
      el.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }, 60);
  }


  private saveCache(): void {
    cacheSet(`patient-detail:${this.operId}`, {
      detail: this.detail, checks: this.checks, completeness: this.completeness,
      questionnaire: this.questionnaire, prepPublished: this.prepPublished,
      summaryContent: this.summaryContent, summarySavedBy: this.summarySavedBy,
      summarySavedAt: this.summarySavedAt,
    });
  }

  loadCompleteness(): void {
    const seq = ++this.completenessSeq;
    this.completenessLoading = true;
    this.completenessError = '';
    this.api.completeness(this.operId).subscribe({
      next: (res) => {
        if (seq !== this.completenessSeq) return;
        this.completenessLoading = false;
        if (res.code === 0) { this.completeness = res.data; this.saveCache(); }
        else this.completenessError = res.message || '资料完整性加载失败';
      },
      error: (err) => {
        if (seq !== this.completenessSeq) return;
        this.completenessLoading = false;
        this.completenessError = err?.error?.message || '资料完整性加载失败，请重试';
      },
    });
  }

  completenessOk(): number {
    if (this.completeness?.okCount != null) return this.completeness.okCount;
    return (this.completeness?.items || []).filter((i) => this.completenessStatus(i.status) === 'ok').length;
  }

  completenessTotal(): number {
    return this.completeness?.total ?? this.completeness?.items?.length ?? 0;
  }

  completenessPercent(): number {
    const total = this.completenessTotal();
    return total ? Math.round((this.completenessOk() / total) * 100) : 0;
  }

  completenessRateLabel(): string {
    const total = this.completenessTotal();
    return total ? percentLabel(this.completenessOk() / total) : '—';
  }

  completenessStatus(status?: string): 'ok' | 'missing' | 'pending' {
    const s = (status || '').toLowerCase();
    if (['ok', 'complete', 'completed', 'done', 'ready', '已齐全', '完整', '已完成'].includes(s)) return 'ok';
    if (['missing', 'lack', 'incomplete', '缺项', '缺失', '未齐全'].includes(s)) return 'missing';
    return 'pending';
  }

  completenessStatusLabel(status?: string): string {
    const kind = this.completenessStatus(status);
    return kind === 'ok' ? '已齐全' : kind === 'missing' ? '缺项' : status || '待确认';
  }

  missingLabels(): string[] {
    const missing = this.completeness?.missing;
    if (Array.isArray(missing) && missing.length) {
      return missing.map((m) => (typeof m === 'string' ? m : m.label || m.key)).filter(Boolean);
    }
    return (this.completeness?.items || [])
      .filter((i) => this.completenessStatus(i.status) === 'missing')
      .map((i) => i.label || i.key);
  }

  loadQuestionnaire(): void {
    const seq = ++this.questionnaireSeq;
    this.questionnaireLoading = true;
    this.questionnaireError = '';
    this.api.preopQuestionnaire(this.operId).subscribe({
      next: (res) => {
        if (seq !== this.questionnaireSeq) return;
        this.questionnaireLoading = false;
        if (res.code === 0) {
          this.questionnaire = res.data;
          this.reviewComment = res.data?.comment || res.data?.reviewComment || '';
          this.saveCache();
        } else {
          this.questionnaireError = res.message || '术前问卷加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.questionnaireSeq) return;
        this.questionnaireLoading = false;
        this.questionnaireError = err?.error?.message || '术前问卷加载失败，请重试';
      },
    });
  }

  questionnaireAnswers(): QuestionnaireAnswer[] {
    const q = this.questionnaire;
    if (!q) return [];
    if (Array.isArray(q.items) && q.items.length) return q.items;
    if (Array.isArray(q.answers)) return q.answers;
    if (q.answers && typeof q.answers === 'object') {
      return Object.entries(q.answers).map(([key, value]) => ({
        key,
        label: this.questionLabel(key),
        value: value as QuestionnaireAnswer['value'],
      }));
    }
    const skip = new Set(['status', 'comment', 'reviewComment', 'submittedAt', 'reviewedBy', 'reviewedAt', 'operId', 'visitID']);
    return Object.entries(q)
      .filter(([k, v]) => !skip.has(k) && v != null && typeof v !== 'object')
      .map(([key, value]) => ({ key, label: this.questionLabel(key), value: value as QuestionnaireAnswer['value'] }));
  }

  private questionLabel(key: string): string {
    const labels: Record<string, string> = {
      allergy: '过敏史', allergies: '过敏史', fasting: '禁食禁饮', medication: '用药情况',
      medications: '用药情况', history: '既往史', pastHistory: '既往史', smoking: '吸烟情况',
      drinking: '饮酒情况', denture: '义齿/松动牙', implant: '体内植入物', note: '补充说明',
    };
    return labels[key] || key;
  }

  answerText(a: QuestionnaireAnswer): string {
    if (a.value == null || a.value === '') return '未填写';
    if (typeof a.value === 'boolean') return a.value ? '是' : '否';
    if (/pain|疼痛/i.test(`${a.key || ''} ${a.label || ''}`)) return painLabel(a.value);
    if (parseDateValue(a.value)) return formatDetailDate(a.value);
    return formatEmbeddedDates(a.value);
  }

  /** 摘要来源值/文书行值：日期、手术间、疼痛、版本、比率统一格式化，不直出原始串。 */
  sourceValue(s: SummaryDraftSource): string {
    return this.displayValue(s.label, s.value);
  }

  docValue(row: { label: string; value: string }): string {
    return this.displayValue(row.label, row.value);
  }

  private displayValue(label: string, value: unknown): string {
    if (value == null || String(value).trim() === '') return '—';
    const raw = String(value).trim();
    if (/手术间|room/i.test(label)) return roomLabel(raw);
    if (/疼痛|pain/i.test(label)) return painLabel(raw);
    if (/版本|version/i.test(label)) return versionLabel(raw);
    if (/率|占比|percent|rate/i.test(label) && /^-?\d+(\.\d+)?%?$/.test(raw)) return percentLabel(raw);
    // 整串日期时间（含 Z/偏移/小数秒/紧凑串）走详情口径转本地；
    // 标签为时间类但解析不了显「—」，不直出原始串；其余替换内嵌 ISO 片段。
    if (parseDateValue(raw)) return formatDetailDate(raw);
    if (/时间|日期|time|date/i.test(label)) return '—';
    return formatEmbeddedDates(raw);
  }

  questionnaireStatusLabel(): string {
    const s = (this.questionnaire?.status || '').toLowerCase();
    if (['approved', 'passed', 'ok', '审核通过', '已通过'].includes(s)) return '审核通过';
    if (['needs_supplement', 'supplement', 'rejected', '需补充', '待补充'].includes(s)) return '需补充';
    if (['submitted', 'pending', '待审核', '已提交'].includes(s)) return '待审核';
    return this.questionnaire?.status || (this.questionnaireAnswers().length ? '待审核' : '患者尚未提交');
  }

  reviewQuestionnaire(status: 'reviewed' | 'need_more'): void {
    if (this.reviewing) return;
    const over = lengthError(this.reviewComment, 1000, '审核留言');
    if (over) { this.reviewInvalid = true; this.reviewError = over; return; }
    if (status === 'need_more' && !this.reviewComment.trim()) {
      this.reviewInvalid = true;
      this.reviewError = '请填写需补充的内容说明后再提交。';
      return;
    }
    this.reviewing = status;
    this.reviewError = '';
    this.reviewFeedback = '';
    this.api.reviewPreopQuestionnaire(this.operId, status, this.reviewComment.trim()).subscribe({
      next: (res) => {
        this.reviewing = '';
        if (res.code === 0) {
          this.questionnaire = { ...(this.questionnaire || {}), ...(res.data || {}), status: res.data?.status || status };
          this.reviewFeedback = status === 'reviewed' ? '已审核通过。' : '已退回需补充，留言已保存。';
        } else {
          this.reviewError = res.message || '审核提交失败，请重试';
        }
      },
      error: (err) => {
        this.reviewing = '';
        this.reviewError = err?.error?.message || '审核提交失败，请检查网络后重试';
      },
    });
  }

  prepItemsText(v: PrepPublishVersion): string {
    return (v.items || []).map((i) => i.title).filter(Boolean).join('、');
  }

  loadPrepPublish(): void {
    const seq = ++this.prepSeq;
    this.prepLoading = true;
    this.prepError = '';
    this.api.prepPublish(this.operId).subscribe({
      next: (res) => {
        if (seq !== this.prepSeq) return;
        this.prepLoading = false;
        if (res.code === 0) {
          this.prepPublished = res.data;
          this.saveCache();
          if (res.data?.items?.length) {
            this.prepItems = res.data.items.map((i) => ({ title: i.title || '', detail: i.detail || '' }));
          }
        } else {
          this.prepError = res.message || '准备事项加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.prepSeq) return;
        this.prepLoading = false;
        this.prepError = err?.error?.message || '准备事项加载失败，请重试';
      },
    });
  }

  addPrepItem(): void {
    this.prepItems.push({ title: '', detail: '' });
  }

  removePrepItem(index: number): void {
    if (this.prepItems.length > 1) this.prepItems.splice(index, 1);
  }

  publishPrep(): void {
    for (let i = 0; i < this.prepItems.length; i++) {
      const overTitle = lengthError(this.prepItems[i].title, 100, `事项 ${i + 1} 标题`);
      if (overTitle) { this.prepInvalidIndex = i; this.prepError = overTitle; return; }
      const overDetail = lengthError(this.prepItems[i].detail, 500, `事项 ${i + 1} 说明`);
      if (overDetail) { this.prepInvalidDetailIndex = i; this.prepError = overDetail; return; }
    }
    const items = this.prepItems
      .map((i) => ({ title: i.title.trim(), detail: (i.detail || '').trim() }))
      .filter((i) => i.title);
    if (!items.length) {
      this.prepInvalidIndex = 0;
      this.prepError = '请至少填写一条准备事项标题后再发布。';
      return;
    }
    if (this.prepPublishing) return;
    this.prepPublishing = true;
    this.prepError = '';
    this.prepFeedback = '';
    this.api.publishPrep(this.operId, items).subscribe({
      next: (res) => {
        this.prepPublishing = false;
        if (res.code === 0) {
          this.prepPublished = { ...(res.data || {}), items: res.data?.items?.length ? res.data.items : items };
          this.prepFeedback = '准备事项已发布，等待患者阅读确认。';
          this.loadPrepPublish();
        } else {
          this.prepError = res.message || '发布失败，编辑内容已保留，请重试';
        }
      },
      error: (err) => {
        this.prepPublishing = false;
        this.prepError = err?.error?.message || '发布失败，编辑内容已保留，请检查网络后重试';
      },
    });
  }

  loadSummaryDraft(): void {
    const seq = ++this.summarySeq;
    this.summaryLoading = true;
    this.summaryError = '';
    this.api.summaryDraft(this.operId).subscribe({
      next: (res) => {
        if (seq !== this.summarySeq) return;
        this.summaryLoading = false;
        if (res.code === 0 && res.data) {
          if (res.data.content) this.summaryContent = res.data.content;
          this.aiDraft = res.data.aiDraft || '';
          this.aiMode = res.data.aiMode || '';
          this.aiModel = res.data.aiModel || '';
          this.summarySavedBy = res.data.savedBy || '';
          this.summarySavedAt = res.data.savedAt || '';
          this.summaryStatus = res.data.status || '';
          this.summaryReviewStatus = res.data.reviewStatus || '';
          this.summaryReviewComment = res.data.reviewComment || '';
          this.summaryReviewedBy = res.data.reviewedBy || '';
          this.summaryReviewedAt = res.data.reviewedAt || '';
        } else if (res.code !== 0) {
          this.summaryError = res.message || '已保存摘要草稿加载失败，编辑前请重试加载，避免覆盖原草稿';
        }
      },
      error: (err) => {
        if (seq !== this.summarySeq) return;
        // 不阻断详情，但必须提示：否则编辑区为空会被误认为无草稿，保存将覆盖已有草稿。
        this.summaryLoading = false;
        this.summaryError = err?.error?.message || '已保存摘要草稿加载失败，编辑前请重试加载，避免覆盖原草稿';
      },
    });
  }

  generateSummary(): void {
    if (this.summaryGenerating || this.summarySaving) return;
    this.summaryGenerating = true;
    this.summaryError = '';
    this.summaryFeedback = '';
    this.api.generateSummaryDraft(this.operId).subscribe({
      next: (res) => {
        this.summaryGenerating = false;
        if (res.code === 0) {
          this.summaryContent = res.data.draft || '';
          this.aiDraft = res.data.aiDraft || '';
          this.aiMode = res.data.aiMode || '';
          this.aiModel = res.data.aiModel || '';
          this.summarySources = res.data.sources || [];
          this.summaryDisclaimer = res.data.disclaimer || '';
          this.summaryGeneratedAt = res.data.generatedAt || '';
          this.summarySavedBy = '';
          this.summarySavedAt = '';
          this.summaryStatus = '';
          this.summaryReviewStatus = '';
          this.summaryReviewComment = '';
          this.summaryReviewedBy = '';
          this.summaryReviewedAt = '';
        } else {
          this.summaryError = res.message || '摘要草稿生成失败，请重试';
        }
      },
      error: (err) => {
        this.summaryGenerating = false;
        this.summaryError = err?.error?.message || '摘要草稿生成失败，请检查网络后重试';
      },
    });
  }

  adoptAiDraft(): void {
    if (!this.aiDraft) return;
    this.summaryContent = this.aiDraft;
    this.summaryFeedback = 'AI润色草稿已填入编辑区，未自动保存，请审核后保存。';
  }

  saveSummary(): void {
    if (this.summarySaving || this.summaryGenerating) return;
    const over = lengthError(this.summaryContent, 4000, '草稿内容');
    if (over) { this.summaryInvalid = true; this.summaryError = over; return; }
    const content = this.summaryContent.trim();
    if (!content) {
      this.summaryInvalid = true;
      this.summaryError = '请先填写草稿内容后再保存。';
      return;
    }
    this.summarySaving = true;
    this.summaryError = '';
    this.summaryFeedback = '';
    this.api.saveSummaryDraft(this.operId, content).subscribe({
      next: (res) => {
        this.summarySaving = false;
        if (res.code === 0) {
          this.summarySavedBy = res.data.savedBy || this.summarySavedBy;
          this.summarySavedAt = res.data.savedAt || new Date().toISOString();
          this.summaryStatus = res.data.status || 'saved';
          this.summaryFeedback = '草稿已保存，仍需医护审核后使用。';
        } else {
          this.summaryError = res.message || '保存失败，编辑内容已保留，请重试';
        }
      },
      error: (err) => {
        this.summarySaving = false;
        this.summaryError = err?.error?.message || '保存失败，编辑内容已保留，请重试';
      },
    });
  }

  summaryReviewLabel(): string {
    const s = (this.summaryReviewStatus || '').toLowerCase();
    if (['approved', 'passed', '已通过'].includes(s)) return '审核通过';
    if (['returned', 'rejected', '已退回'].includes(s)) return '已退回修改';
    return this.summarySavedAt ? '待审核' : '未保存草稿';
  }

  reviewSummary(result: 'approved' | 'returned'): void {
    if (this.summaryReviewing || this.summarySaving || this.summaryGenerating) return;
    if (!this.summarySavedAt) {
      this.summaryError = '请先保存草稿后再审核。';
      return;
    }
    const over = lengthError(this.summaryReviewDraft, 1000, '审核留言');
    if (over) { this.summaryReviewInvalid = true; this.summaryError = over; return; }
    const comment = this.summaryReviewDraft.trim();
    if (result === 'returned' && !comment) {
      this.summaryReviewInvalid = true;
      this.summaryError = '退回时请填写审核留言。';
      return;
    }
    this.summaryReviewing = result;
    this.summaryError = '';
    this.summaryFeedback = '';
    this.api.reviewSummaryDraft(this.operId, result, comment).subscribe({
      next: (res) => {
        this.summaryReviewing = '';
        if (res.code === 0) {
          this.summaryReviewStatus = res.data?.reviewStatus || result;
          this.summaryReviewComment = res.data?.reviewComment || comment;
          this.summaryReviewedBy = res.data?.reviewedBy || this.summaryReviewedBy;
          this.summaryReviewedAt = res.data?.reviewedAt || new Date().toISOString();
          if (res.data?.status) this.summaryStatus = res.data.status;
          this.summaryReviewDraft = '';
          this.summaryFeedback =
            result === 'approved' ? '摘要草稿审核通过。' : '摘要草稿已退回，留言已保存。';
        } else {
          this.summaryError = res.message || '审核提交失败，请重试';
        }
      },
      error: (err) => {
        this.summaryReviewing = '';
        this.summaryError = err?.error?.message || '审核提交失败，请检查网络后重试';
      },
    });
  }

  load(): void {
    const seq = ++this.detailSeq;
    this.loading = true;
    this.error = '';
    this.api.patientDetail(this.operId).subscribe({
      next: (res) => {
        if (seq !== this.detailSeq) return;
        this.loading = false;
        if (res.code === 0) { this.detail = res.data; this.saveCache(); this.scrollAiTarget(); }
        else this.error = res.message || '加载失败';
      },
      error: (err) => {
        if (seq !== this.detailSeq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  loadChecks(): void {
    const seq = ++this.checksSeq;
    this.checksLoading = true;
    this.checksError = '';
    this.api.listChecks(this.operId).subscribe({
      next: (res) => {
        if (seq !== this.checksSeq) return;
        this.checksLoading = false;
        if (res.code === 0) {
          this.checks = (res.data.list || []).map((c) => ({ ...c, checked: !!c.checked }));
          this.saveCache();
        } else {
          this.checksError = res.message || '核查记录加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.checksSeq) return;
        this.checksLoading = false;
        this.checksError = err?.error?.message || '核查记录加载失败，请重试';
      },
    });
  }

  checkFor(item: string): CheckItem | undefined {
    return this.checks.find((c) => c.item === item);
  }

  isChecked(item: string): boolean {
    return !!this.checkFor(item)?.checked;
  }

  isSaving(item: string): boolean {
    return this.savingChecks.has(item);
  }

  toggleCheck(item: string): void {
    if (this.isSaving(item)) return;
    const prev = this.checkFor(item);
    const prevChecked = !!prev?.checked;
    const next = !prevChecked;
    this.checkError = '';
    // 乐观更新，失败回滚
    if (prev) prev.checked = next;
    else this.checks.push({ item, checked: next });
    this.savingChecks.add(item);
    this.api.saveCheck(this.operId, item, next).subscribe({
      next: (res) => {
        this.savingChecks.delete(item);
        if (res.code === 0) {
          const cur = this.checkFor(item);
          if (cur) {
            cur.checked = next;
            if (res.data?.staffName) cur.staffName = res.data.staffName;
            if (res.data?.updatedAt) cur.updatedAt = res.data.updatedAt;
            if (res.data?.stage) cur.stage = res.data.stage;
            if (res.data?.role) cur.role = res.data.role;
          }
          // 拉取服务端确认人/时间（静默刷新，不打断操作）
          this.refreshCheckMeta();
        } else {
          this.rollback(item, prevChecked);
          this.checkError = res.message || '核查保存失败，已恢复原状态';
        }
      },
      error: (err) => {
        this.savingChecks.delete(item);
        this.rollback(item, prevChecked);
        this.checkError = err?.error?.message || '核查保存失败，已恢复原状态，请重试';
      },
    });
  }

  private rollback(item: string, checked: boolean): void {
    const cur = this.checkFor(item);
    if (cur) cur.checked = checked;
  }

  private refreshCheckMeta(): void {
    const seq = ++this.checksSeq;
    this.api.listChecks(this.operId).subscribe({
      next: (res) => {
        if (seq !== this.checksSeq) return;
        if (res.code === 0 && res.data.list?.length) {
          this.checks = res.data.list.map((c) => ({ ...c, checked: !!c.checked }));
        }
      },
      error: () => {
        // 保存本身已成功，仅确认人/时间刷新失败：提示但不回滚勾选状态。
        if (seq === this.checksSeq) this.checkError = '核查已保存，确认信息刷新失败，重新进入可查看';
      },
    });
  }

  loadDoc(type: string): void {
    if (this.docType === type && (this.doc || this.docError) && !this.docLoading) {
      this.docType = '';
      this.doc = null;
      this.docError = '';
      return;
    }
    const seq = ++this.docSeq;
    this.docType = type;
    this.docError = '';
    this.docLoading = true;
    this.api.document(this.operId, type).subscribe({
      next: (res) => {
        if (seq !== this.docSeq) return;
        this.docLoading = false;
        if (res.code === 0) this.doc = res.data;
        else this.docError = res.message || '文书加载失败';
      },
      error: (err) => {
        if (seq !== this.docSeq) return;
        this.docLoading = false;
        this.docError = err?.error?.message || '文书加载失败，请重试';
      },
    });
  }

  retryDoc(): void {
    const type = this.docType;
    this.docType = '';
    this.docError = '';
    if (type) this.loadDoc(type);
  }

  nodes(): TimelineNode[] {
    return this.detail?.timeline?.nodes || [];
  }

  /** 依次尝试多个字段路径，兼容后端字段演进。 */
  pvAny(paths: string[]): string {
    for (const p of paths) {
      const v = this.pv(p);
      if (v !== '—') return v;
    }
    return '—';
  }

  pv(path: string): string {
    const d = this.detail as unknown as Record<string, Record<string, unknown>> | null;
    if (!d) return '—';
    const parts = path.split('.');
    let cur: unknown = d;
    for (const p of parts) {
      if (cur == null || typeof cur !== 'object') return '—';
      cur = (cur as Record<string, unknown>)[p];
    }
    if (cur == null || cur === '') return '—';
    return String(cur);
  }

  aiModeText(mode: string, model: string): string {
    return aiModeLabel(mode) + (mode === 'llm' && model ? ` · ${model}` : '');
  }

  get aiCheckCheckedCount(): number {
    return (this.aiCheck?.items || []).filter((i) => i.checked).length;
  }

  /** AI 术前核查要点：逐项展示 status，勾选仅本地确认，不保存。 */
  genAiChecklist(): void {
    if (this.aiCheckBusy) return;
    this.aiCheckBusy = true;
    this.aiCheckError = '';
    this.aiCheckFeedback = '';
    this.api.aiPreopChecklist(this.operId).subscribe({
      next: (res) => {
        this.aiCheckBusy = false;
        if (res.code !== 0) {
          this.aiCheckError = res.message || '核查要点生成失败，已有内容已保留，请重试';
          return;
        }
        const r = res.data || {};
        const items: AiCheckView[] = (r.items || []).map((it, i) => {
          const st = aiStatusInfo(it?.status);
          return {
            key: it?.key || `item-${i}`,
            label: it?.label || '核查要点',
            detail: formatEmbeddedDates(it?.detail || ''),
            source: formatEmbeddedDates(it?.source || ''),
            statusLabel: st.label,
            statusKind: st.kind,
            checked: false,
          };
        });
        const draft = (r.draftText || '').trim() ||
          items.map((it) => `${it.label}${it.detail ? `：${it.detail}` : ''}（${it.statusLabel}）`).join('\n');
        this.aiCheck = {
          title: r.title || '', mode: r.mode || '', model: r.model || '',
          note: formatEmbeddedDates(r.note || ''), items, draft,
        };
        this.aiCheckFeedback = items.length || draft
          ? '核查要点已生成，请逐项人工确认（勾选仅在本页记录）。'
          : '未生成核查要点，资料可能不足，请人工核对后重试。';
      },
      error: (err) => {
        this.aiCheckBusy = false;
        this.aiCheckError = err?.error?.message || '核查要点生成失败，已有内容已保留，请检查网络后重试';
      },
    });
  }

  async copyAiCheckDraft(): Promise<void> {
    const ok = await copyAiText(this.aiCheck?.draft || '');
    this.aiCheckFeedback = ok ? '核查要点已复制。' : '复制失败，请长按或选中文本手动复制。';
    if (ok) this.aiCheckError = '';
  }

  /** AI 访视记录整理：输入文本 -> 结构化条目 + 草稿，可复制/填入访视记录。 */
  genAiVisit(): void {
    if (this.aiVisitBusy) return;
    const text = this.aiVisitInput.trim();
    if (!text) {
      this.aiVisitInvalid = true;
      this.aiVisitError = '请先输入访视记录文本。';
      return;
    }
    const over = lengthError(text, 4000, '访视记录文本');
    if (over) { this.aiVisitInvalid = true; this.aiVisitError = over; return; }
    this.aiVisitBusy = true;
    this.aiVisitError = '';
    this.aiVisitFeedback = '';
    this.api.aiVisitStructure(this.operId, text).subscribe({
      next: (res) => {
        this.aiVisitBusy = false;
        if (res.code !== 0) {
          this.aiVisitError = res.message || '访视记录整理失败，输入与已有结果已保留，请重试';
          return;
        }
        const r = res.data || {};
        const entries = (r.entries || []).map((en) => ({
          label: en?.label || '条目',
          value: aiValueText(en?.value),
        }));
        const draft = (r.draftText || '').trim() ||
          entries.map((en) => `${en.label}：${en.value}`).join('\n');
        this.aiVisit = {
          operId: r.operId || this.operId,
          mode: r.mode || '', model: r.model || '',
          note: formatEmbeddedDates(r.note || ''), entries, draft,
        };
        this.aiVisitFeedback = entries.length || draft
          ? '访视记录已整理，请人工核对后复制或填入访视记录。'
          : '未整理出条目，请补充访视文本后重试。';
      },
      error: (err) => {
        this.aiVisitBusy = false;
        this.aiVisitError = err?.error?.message || '访视记录整理失败，输入与已有结果已保留，请检查网络后重试';
      },
    });
  }

  async copyAiVisitDraft(): Promise<void> {
    const ok = await copyAiText(this.aiVisit?.draft || '');
    this.aiVisitFeedback = ok ? '整理结果已复制。' : '复制失败，请长按或选中文本手动复制。';
    if (ok) this.aiVisitError = '';
  }

  /** 填入访视记录：仅内存暂存并跳转访视页填表单，不自动保存。 */
  fillVisitDraft(): void {
    const text = (this.aiVisit?.draft || '').trim();
    if (!text) {
      this.aiVisitError = '暂无整理结果可填入。';
      return;
    }
    const over = lengthError(text, 1000, '访视记录');
    if (over) {
      this.aiVisitError = `${over}，请删减后再填入（或复制后手动填写）。`;
      return;
    }
    setPendingVisitDraft(this.aiVisit?.operId || this.operId, text);
    void this.router.navigate(['/visits']);
  }

  /** 摘要来源定位：按 locator/target 或标签关键词滚动到详情对应区域。 */
  scrollToSource(s: SummaryDraftSource): void {
    const hint = `${s.target || ''} ${s.locator || ''} ${s.label || ''}`.toLowerCase();
    const map: [RegExp, string, string][] = [
      [/document|文书|麻醉单|术前单|复苏|镇痛/, 'detail-documents', '文书区域'],
      [/check|核查/, 'detail-checks', '术前核查区域'],
      [/questionnaire|问卷|自报/, 'detail-questionnaire', '术前问卷区域'],
      [/completeness|完整性|缺项/, 'detail-completeness', '资料完整性区域'],
      [/prep|准备/, 'detail-prep', '准备事项区域'],
      [/progress|timeline|进度|节点|阶段/, 'detail-progress', '进度节点区域'],
      [/basic|patient|诊断|手术|科室|asa|禁食|麻醉/, 'detail-basic', '患者基本信息区域'],
    ];
    const hit = map.find(([re]) => re.test(hint));
    if (!hit) {
      this.sourceHint = `来源「${s.label}」暂无对应定位区域，请在详情中人工核对。`;
      return;
    }
    const el = document.getElementById(hit[1]);
    if (!el) {
      this.sourceHint = `未找到${hit[2]}，请刷新后重试。`;
      return;
    }
    this.sourceHint = `已定位到${hit[2]}：${s.label}`;
    el.scrollIntoView({ behavior: 'smooth', block: 'start' });
    el.classList.add('source-flash');
    if (this.flashTimer) clearTimeout(this.flashTimer);
    this.flashTimer = setTimeout(() => el.classList.remove('source-flash'), 1600);
  }
}
