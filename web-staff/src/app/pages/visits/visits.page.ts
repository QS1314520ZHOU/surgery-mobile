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
import { copyAiText, peekPendingVisitDraft, setPendingVisitDraft, takePendingVisitDraft } from '../../core/ai-draft';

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

  /**
   * 患者详情「访视记录整理」带入但尚未填入的结果（目标不在当前列表/
   * 加载失败/合并超限时展示，可编辑复制或放弃，不静默丢失、不自动保存）。
   */
  aiPendingOperId = '';
  aiPendingDraft = '';
  aiPendingReason = '';
  aiPendingFeedback = '';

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
    const pending = peekPendingVisitDraft();
    if (pending) {
      this.aiPendingOperId = pending.operId;
      this.aiPendingDraft = pending.text;
      this.aiPendingReason = '正在加载访视列表，整理结果将填入对应患者的访视记录（未保存）。';
    }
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
          this.applyPendingVisitDraft();
          cacheSet(`visits:${this.filter}`, { list: this.list, pendingCount: this.pendingCount, surveyPendingCount: this.surveyPendingCount });
        } else {
          this.error = res.message || '加载失败';
          this.keepPendingVisitDraft('访视列表加载失败，整理结果尚未填入，保留在下方，可复制后手动填写或重试加载。');
        }
      },
      error: (err) => {
        if (seq !== this.seq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
        this.keepPendingVisitDraft('访视列表加载失败，整理结果尚未填入，保留在下方，可复制后手动填写或重试加载。');
      },
    });
  }

  /**
   * 患者详情「访视记录整理」填入：仅填表单待人工确认，不自动保存。
   * 已有访视记录保留、整理结果追加其后；目标不在当前列表或合并超
   * 1000 字时不填入，保留展示供复制/删减，避免静默丢失或覆盖。
   */
  private applyPendingVisitDraft(): void {
    const pending = peekPendingVisitDraft();
    if (!pending) {
      this.aiPendingOperId = '';
      this.aiPendingDraft = '';
      this.aiPendingReason = '';
      return;
    }
    if (!this.list.some((v) => v.operId === pending.operId)) {
      this.keepPendingVisitDraft(
        '该患者不在当前访视列表中（访视列表为近 7 天已完成/术后手术，或当前筛选下无此患者），整理结果尚未填入，保留在下方，可复制后手动填写，或切换筛选后自动填入。'
      );
      return;
    }
    const text = pending.text.trim();
    if (!text) {
      this.keepPendingVisitDraft('整理结果为空，尚未填入，可放弃此结果后重新整理。');
      return;
    }
    const cur = (this.drafts[pending.operId] || '').trim();
    const next = !cur || cur === text ? text : cur.includes(text) ? cur : `${cur}\n${text}`;
    if (next.length > 1000) {
      this.keepPendingVisitDraft(
        '整理结果与已有访视记录合并后超过 1000 字，尚未填入，保留在下方，请删减后复制手动填写。'
      );
      return;
    }
    takePendingVisitDraft(pending.operId);
    this.drafts[pending.operId] = next;
    this.expandedId = pending.operId;
    this.aiPendingOperId = '';
    this.aiPendingDraft = '';
    this.aiPendingReason = '';
    this.aiPendingFeedback = '';
    this.actionDone = cur && cur !== text && !cur.includes(text)
      ? '整理结果已追加到已有访视记录之后，未保存，请人工核对后手动记录。'
      : '整理结果已填入访视记录，未保存，请人工核对后手动记录。';
  }

  private keepPendingVisitDraft(reason: string): void {
    const pending = peekPendingVisitDraft();
    if (!pending) return;
    this.aiPendingOperId = pending.operId;
    this.aiPendingDraft = pending.text;
    this.aiPendingReason = reason;
  }

  /** 未填入整理结果编辑同步回内存暂存，切换筛选后填入的是编辑后文本。 */
  onAiPendingDraftChange(text: string): void {
    if (this.aiPendingOperId) setPendingVisitDraft(this.aiPendingOperId, text);
  }

  async copyAiPendingDraft(): Promise<void> {
    const ok = await copyAiText(this.aiPendingDraft);
    this.aiPendingFeedback = ok
      ? '整理结果已复制，未保存，请粘贴到访视记录后人工核对。'
      : '复制失败，请长按或选中文本手动复制。';
  }

  discardAiPendingDraft(): void {
    if (this.aiPendingOperId) takePendingVisitDraft(this.aiPendingOperId);
    this.aiPendingOperId = '';
    this.aiPendingDraft = '';
    this.aiPendingReason = '';
    this.aiPendingFeedback = '';
    this.actionDone = '已放弃未填入的整理结果。';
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
