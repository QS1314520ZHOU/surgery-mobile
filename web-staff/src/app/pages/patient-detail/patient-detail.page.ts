import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import {
  ApiService,
  CheckItem,
  PatientDetail,
  SummaryDraftSource,
  TimelineNode,
  StructuredDoc,
} from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-patient-detail',
  imports: [DatePipe, FormsModule, RouterLink, BottomNavComponent],
  templateUrl: './patient-detail.page.html',
  styleUrl: './patient-detail.page.scss',
})
export class PatientDetailPage implements OnInit {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);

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
  summarySources: SummaryDraftSource[] = [];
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

  ngOnInit(): void {
    this.operId = this.route.snapshot.paramMap.get('operId') || '';
    this.load();
    this.loadChecks();
    this.loadSummaryDraft();
  }

  loadSummaryDraft(): void {
    this.summaryLoading = true;
    this.api.summaryDraft(this.operId).subscribe({
      next: (res) => {
        this.summaryLoading = false;
        if (res.code === 0 && res.data?.content) {
          this.summaryContent = res.data.content;
          this.summarySavedBy = res.data.savedBy || '';
          this.summarySavedAt = res.data.savedAt || '';
          this.summaryStatus = res.data.status || '';
        }
      },
      error: () => {
        // 已保存草稿加载失败不阻断详情，生成/保存时再提示
        this.summaryLoading = false;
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
          this.summarySources = res.data.sources || [];
          this.summaryDisclaimer = res.data.disclaimer || '';
          this.summaryGeneratedAt = res.data.generatedAt || '';
          this.summarySavedBy = '';
          this.summarySavedAt = '';
          this.summaryStatus = '';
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

  saveSummary(): void {
    const content = this.summaryContent.trim();
    if (!content || this.summarySaving || this.summaryGenerating) return;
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

  load(): void {
    this.loading = true;
    this.error = '';
    this.api.patientDetail(this.operId).subscribe({
      next: (res) => {
        this.loading = false;
        if (res.code === 0) this.detail = res.data;
        else this.error = res.message || '加载失败';
      },
      error: (err) => {
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  loadChecks(): void {
    this.checksLoading = true;
    this.checksError = '';
    this.api.listChecks(this.operId).subscribe({
      next: (res) => {
        this.checksLoading = false;
        if (res.code === 0) {
          this.checks = (res.data.list || []).map((c) => ({ ...c, checked: !!c.checked }));
        } else {
          this.checksError = res.message || '核查记录加载失败';
        }
      },
      error: (err) => {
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
    this.api.listChecks(this.operId).subscribe({
      next: (res) => {
        if (res.code === 0 && res.data.list?.length) {
          this.checks = res.data.list.map((c) => ({ ...c, checked: !!c.checked }));
        }
      },
    });
  }

  loadDoc(type: string): void {
    if (this.docLoading) return;
    if (this.docType === type && (this.doc || this.docError)) {
      this.docType = '';
      this.doc = null;
      this.docError = '';
      return;
    }
    const seq = ++this.docSeq;
    this.docType = type;
    this.doc = null;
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
}
