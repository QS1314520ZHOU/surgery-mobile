import { Component, OnInit, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import {
  ApiService,
  VisitFilter,
  VisitItem,
  VisitStatus,
} from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';
import { TokenService } from '../../core/token.service';
import { DetailDatePipe, InitialLabelPipe, ListDatePipe, PainLabelPipe, RoomLabelPipe, lengthError } from '../../core/format';
import { cacheGet, cacheSet } from '../../core/page-cache';
import { peekPendingVisitDraft, takePendingVisitDraft } from '../../core/ai-draft';

/**
 * 术后访视（S08）：待访视列表、问卷回收查看、访视记录与分配。
 * 问卷为患者自报，访视记录为医护确认，两者分开展示。
 */
@Component({
  selector: 'app-visits',
  imports: [DetailDatePipe, InitialLabelPipe, ListDatePipe, PainLabelPipe, RoomLabelPipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './visits.page.html',
})
export class VisitsPage implements OnInit {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private tokens = inject(TokenService);

  readonly filters: { value: VisitFilter; label: string }[] = [
    { value: 'all', label: '全部' },
    { value: 'pending', label: '待访视' },
    { value: 'done', label: '已访视' },
  ];

  filter: VisitFilter = 'all';
  list: VisitItem[] = [];
  pendingCount: number | null = null;
  surveyPendingCount: number | null = null;
  loading = true;
  error = '';

  expandedId = '';
  /** 访视记录草稿，按 operId 保存，失败时保留输入。 */
  drafts: Record<string, string> = {};
  /** 正在提交的 operId（分配/记录共用，防重复提交）。 */
  submittingId = '';
  actionError = '';
  actionDone = '';

  /** 批量分配：已勾选的待访视 operId 集合。 */
  selected = new Set<string>();
  batchAssignee = '';
  batchSubmitting = false;
  confirmingReturnId = '';
  noteInvalidId = '';
  batchInvalid = false;

  private seq = 0;

  get myName(): string {
    return this.tokens.user?.trueName || '';
  }

  ngOnInit(): void {
    const status = this.route.snapshot.queryParamMap.get('status');
    if (status === 'pending' || status === 'done' || status === 'all') {
      this.filter = status;
    }
    const cached = cacheGet<{ list: VisitItem[]; pendingCount: number | null; surveyPendingCount: number | null }>(`visits:${this.filter}`);
    if (cached) { this.list = cached.list; this.pendingCount = cached.pendingCount; this.surveyPendingCount = cached.surveyPendingCount; }
    this.load();
  }

  load(): void {
    const seq = ++this.seq;
    const cached = cacheGet<{ list: VisitItem[]; pendingCount: number | null; surveyPendingCount: number | null }>(`visits:${this.filter}`);
    if (cached) { this.list = cached.list; this.pendingCount = cached.pendingCount; this.surveyPendingCount = cached.surveyPendingCount; }
    this.loading = true;
    this.error = '';
    this.api.visits(this.filter).subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = (res.data.list || []).map((v) => ({
            ...v,
            sex: this.sexLabel(v.sex),
          }));
          this.pendingCount =
            res.data.pendingCount ??
            this.list.filter((v) => !this.isDone(v)).length;
          this.surveyPendingCount =
            res.data.surveyPendingCount ??
            this.list.filter((v) => !v.surveySubmitted).length;
          for (const v of this.list) {
            if (this.drafts[v.operId] === undefined) {
              this.drafts[v.operId] = v.visitNote || '';
            }
          }
          // 患者详情「访视记录整理」填入：仅填表单待人工确认，不自动保存；消费后即清
          const pending = peekPendingVisitDraft();
          if (pending && this.list.some((v) => v.operId === pending.operId)) {
            this.drafts[pending.operId] = takePendingVisitDraft(pending.operId);
            this.expandedId = pending.operId;
            this.actionDone = '整理结果已填入访视记录，未保存，请人工核对后手动记录。';
          }
          cacheSet(`visits:${this.filter}`, { list: this.list, pendingCount: this.pendingCount, surveyPendingCount: this.surveyPendingCount });
        } else {
          this.error = res.message || '加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.seq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  setFilter(value: VisitFilter): void {
    if (this.filter === value) return;
    this.filter = value;
    this.expandedId = '';
    this.selected.clear();
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { status: value === 'all' ? null : value },
      queryParamsHandling: 'merge',
      replaceUrl: true,
    });
    this.load();
  }

  toggle(v: VisitItem): void {
    this.expandedId = this.expandedId === v.operId ? '' : v.operId;
    this.actionError = '';
    this.actionDone = '';
    if (this.drafts[v.operId] === undefined) {
      this.drafts[v.operId] = v.visitNote || '';
    }
  }

  isDone(v: VisitItem): boolean {
    const s = (v.visitStatus || 'pending').toLowerCase();
    return ['done', 'completed', '已访视', '已完成'].includes(s);
  }

  sexLabel(sex?: string): string {
    if (sex === 'male' || sex === '男' || sex === 'm') return '男';
    if (sex === 'female' || sex === '女' || sex === 'f') return '女';
    return sex || '';
  }

  visitLabel(v: VisitItem): string {
    return this.isDone(v) ? '已访视' : '待访视';
  }

  surveyLabel(v: VisitItem): string {
    return v.surveySubmitted ? '问卷已回收' : '问卷待回收';
  }

  isMine(v: VisitItem): boolean {
    return !!this.myName && v.assignee === this.myName;
  }

  assignToMe(v: VisitItem): void {
    if (this.submittingId || this.isMine(v)) return;
    this.submittingId = v.operId;
    this.actionError = '';
    this.actionDone = '';
    this.api.assignVisit(v.operId).subscribe({
      next: (res) => {
        this.submittingId = '';
        if (res.code === 0) {
          v.assignee = res.data?.assignee || this.myName || v.assignee;
          this.actionDone = '已分配给我。';
        } else {
          this.actionError = res.message || '分配失败，请重试';
        }
      },
      error: (err) => {
        this.submittingId = '';
        this.actionError = err?.error?.message || '分配失败，请检查网络后重试';
      },
    });
  }

  askReturn(v: VisitItem): void {
    this.confirmingReturnId = v.operId;
    this.actionError = '';
    this.actionDone = '';
  }

  cancelReturn(): void { this.confirmingReturnId = ''; }

  record(v: VisitItem, status: VisitStatus): void {
    if (this.submittingId) return;
    const over = lengthError(this.drafts[v.operId], 1000, '访视记录');
    if (over) { this.noteInvalidId = v.operId; this.actionError = over; return; }
    const note = (this.drafts[v.operId] || '').trim();
    if (status === 'done' && !note) {
      this.noteInvalidId = v.operId;
      this.actionError = '标记已访视前请先填写访视记录。';
      return;
    }
    this.confirmingReturnId = '';
    this.submittingId = v.operId;
    this.actionError = '';
    this.actionDone = '';
    this.api.recordVisit(v.operId, note, status).subscribe({
      next: (res) => {
        this.submittingId = '';
        if (res.code === 0) {
          const wasDone = this.isDone(v);
          v.visitStatus = res.data?.visitStatus || status;
          v.visitNote = note;
          if (status === 'done') {
            v.visitedBy = this.myName || v.visitedBy;
            v.visitedAt = new Date().toISOString();
            if (this.pendingCount !== null && !wasDone && this.pendingCount > 0) {
              this.pendingCount -= 1;
            }
            this.actionDone = '访视记录已保存，已标记为已访视。';
          } else {
            v.visitedBy = undefined;
            v.visitedAt = undefined;
            if (this.pendingCount !== null && wasDone) {
              this.pendingCount += 1;
            }
            this.actionDone = '已退回待访视，记录草稿已保存。';
          }
          // 当前筛选与新状态不一致时，列表即时同步
          if (
            (this.filter === 'pending' && this.isDone(v)) ||
            (this.filter === 'done' && !this.isDone(v))
          ) {
            this.list = this.list.filter((x) => x.operId !== v.operId);
            this.expandedId = '';
          }
        } else {
          this.actionError = res.message || '保存失败，请重试';
        }
      },
      error: (err) => {
        this.submittingId = '';
        this.actionError =
          err?.error?.message || '保存失败，请检查网络后重试（输入已保留）';
      },
    });
  }

  pendingVisible(): VisitItem[] {
    return this.list.filter((v) => !this.isDone(v));
  }

  isSelected(v: VisitItem): boolean {
    return this.selected.has(v.operId);
  }

  toggleSelect(v: VisitItem, checked: boolean): void {
    if (checked) this.selected.add(v.operId);
    else this.selected.delete(v.operId);
  }

  allPendingSelected(): boolean {
    const pending = this.pendingVisible();
    return pending.length > 0 && pending.every((v) => this.selected.has(v.operId));
  }

  toggleSelectAll(checked: boolean): void {
    for (const v of this.pendingVisible()) {
      if (checked) this.selected.add(v.operId);
      else this.selected.delete(v.operId);
    }
  }

  selectedCount(): number {
    return this.pendingVisible().filter((v) => this.selected.has(v.operId)).length;
  }

  batchAssign(toMe: boolean): void {
    if (this.batchSubmitting) return;
    const operIds = this.pendingVisible()
      .filter((v) => this.selected.has(v.operId))
      .map((v) => v.operId);
    if (!operIds.length) {
      this.actionError = '请先勾选待访视病例。';
      return;
    }
    const over = lengthError(this.batchAssignee, 50, '指定责任人姓名');
    if (!toMe && over) { this.batchInvalid = true; this.actionError = over; return; }
    const assignee = toMe ? undefined : this.batchAssignee.trim();
    if (!toMe && !assignee) {
      this.batchInvalid = true;
      this.actionError = '请填写指定责任人姓名，或使用“批量分配给我”。';
      return;
    }
    this.batchSubmitting = true;
    this.actionError = '';
    this.actionDone = '';
    this.api.batchAssignVisits(operIds, assignee).subscribe({
      next: (res) => {
        this.batchSubmitting = false;
        if (res.code === 0) {
          const name = res.data?.assignee || assignee || this.myName;
          for (const v of this.list) {
            if (operIds.includes(v.operId)) v.assignee = name || v.assignee;
          }
          this.selected.clear();
          const n = res.data?.updated ?? res.data?.count ?? operIds.length;
          this.actionDone = `已批量分配 ${n} 例给${name || '指定责任人'}。`;
        } else {
          this.actionError = res.message || '批量分配失败，请重试';
        }
      },
      error: (err) => {
        this.batchSubmitting = false;
        this.actionError = err?.error?.message || '批量分配失败，请检查网络后重试';
      },
    });
  }
}
