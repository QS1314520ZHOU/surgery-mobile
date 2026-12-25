import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { Subscription } from 'rxjs';
import { RealtimeService } from '../../core/realtime.service';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiService, NotificationItem } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { TokenService } from '../../core/token.service';
import { ListDatePipe, lengthError } from '../../core/format';
import { cacheGet, cacheSet } from '../../core/page-cache';

export type TodoStatus = 'pending' | 'processing' | 'processed';
type StatusFilter = 'all' | TodoStatus;
type SourceFilter = 'all' | 'emergency' | 'check' | 'visit' | 'handover' | 'other';
type AssigneeFilter = 'all' | 'mine' | 'unassigned';
type SortMode = 'newest' | 'oldest';

@Component({
  selector: 'app-notifications',
  imports: [ListDatePipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './notifications.page.html',
  styleUrl: './notifications.page.scss',
})
export class NotificationsPage implements OnInit, OnDestroy {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private realtime = inject(RealtimeService);
  private subs = new Subscription();
  hasNewEvents = false;

  list: NotificationItem[] = [];
  pendingCount: number | null = null;
  loading = true;
  error = '';
  processError = '';
  processingId = '';
  actingId = '';
  transferOpenId = '';
  confirmingProcessId = '';
  transferInvalidId = '';
  transferTo: Record<string, string> = {};
  overdueOnly = false;
  private seq = 0;

  statusFilter: StatusFilter = 'all';
  sourceFilter: SourceFilter = 'all';
  assigneeFilter: AssigneeFilter = 'all';
  sortMode: SortMode = 'newest';
  pinHigh = true;

  readonly statusOptions: { value: StatusFilter; label: string }[] = [
    { value: 'all', label: '全部' },
    { value: 'pending', label: '待处理' },
    { value: 'processing', label: '处理中' },
    { value: 'processed', label: '已处理' },
  ];
  readonly sourceOptions: { value: SourceFilter; label: string }[] = [
    { value: 'all', label: '全部来源' },
    { value: 'emergency', label: '急诊' },
    { value: 'check', label: '核查' },
    { value: 'visit', label: '术后访视' },
    { value: 'handover', label: '交接班' },
    { value: 'other', label: '其他' },
  ];
  readonly assigneeOptions: { value: AssigneeFilter; label: string }[] = [
    { value: 'all', label: '全部责任人' },
    { value: 'mine', label: '与我相关' },
    { value: 'unassigned', label: '未分配' },
  ];

  ngOnInit(): void {
    const qp = this.route.snapshot.queryParamMap;
    const status = qp.get('status');
    if (this.statusOptions.some((o) => o.value === status)) {
      this.statusFilter = status as StatusFilter;
    }
    const source = qp.get('source');
    if (this.sourceOptions.some((o) => o.value === source)) {
      this.sourceFilter = source as SourceFilter;
    }
    const assignee = qp.get('assignee');
    if (this.assigneeOptions.some((o) => o.value === assignee)) {
      this.assigneeFilter = assignee as AssigneeFilter;
    }
    if (qp.get('sort') === 'oldest') this.sortMode = 'oldest';
    if (qp.get('pin') === '0') this.pinHigh = false;
    this.overdueOnly = qp.get('overdue') === '1';
    const cached = cacheGet<{ list: NotificationItem[]; pendingCount: number | null }>('notifications');
    if (cached) { this.list = cached.list; this.pendingCount = cached.pendingCount; }
    this.load();
    // 实时事件：无正在进行的操作时静默刷新，否则提示点击刷新，避免打断转交输入。
    this.subs.add(this.realtime.events$.subscribe(() => {
      if (this.actingId || this.processingId || this.transferOpenId) {
        this.hasNewEvents = true;
      } else {
        this.load(true);
      }
    }));
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
  }

  refreshFromBanner(): void {
    this.hasNewEvents = false;
    this.load(true);
  }

  load(silent = false): void {
    const seq = ++this.seq;
    if (!silent) this.loading = true;
    this.error = '';
    this.api.notifications().subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list || [];
          this.pendingCount =
            res.data.pendingCount ??
            this.list.filter((n) => this.isPending(n)).length;
          cacheSet('notifications', { list: this.list, pendingCount: this.pendingCount });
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

  /** 顶部统计：待处理含处理中；高优先级只统计未办结，避免已处理的高优先级长期占数。 */
  get stats(): { pending: number; high: number; processed: number; overdue: number } {
    let pending = 0;
    let high = 0;
    let processed = 0;
    let overdue = 0;
    for (const n of this.list) {
      if (this.statusOf(n) === 'processed') {
        processed += 1;
      } else {
        pending += 1;
        if (this.isHigh(n)) high += 1;
        if (this.isOverdue(n)) overdue += 1;
      }
    }
    return { pending, high, processed, overdue };
  }

  get visible(): NotificationItem[] {
    const filtered = this.list.filter(
      (n) =>
        (this.statusFilter === 'all' || this.statusOf(n) === this.statusFilter) &&
        (this.sourceFilter === 'all' || this.sourceCategory(n) === this.sourceFilter) &&
        (this.assigneeFilter === 'all' ||
          (this.assigneeFilter === 'mine' ? this.isMine(n) : !this.assigneeOf(n))) &&
        (!this.overdueOnly || this.isOverdue(n))
    );
    const dir = this.sortMode === 'newest' ? -1 : 1;
    return filtered.sort((a, b) => {
      if (this.pinHigh) {
        const pin = Number(this.isHigh(b)) - Number(this.isHigh(a));
        if (pin !== 0) return pin;
      }
      return dir * (this.timeOf(a) - this.timeOf(b));
    });
  }

  get hasActiveFilters(): boolean {
    return (
      this.statusFilter !== 'all' ||
      this.sourceFilter !== 'all' ||
      this.assigneeFilter !== 'all' ||
      this.overdueOnly
    );
  }

  private syncQuery(): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      replaceUrl: true,
      queryParams: {
        status: this.statusFilter !== 'all' ? this.statusFilter : null,
        source: this.sourceFilter !== 'all' ? this.sourceFilter : null,
        assignee: this.assigneeFilter !== 'all' ? this.assigneeFilter : null,
        sort: this.sortMode !== 'newest' ? this.sortMode : null,
        pin: this.pinHigh ? null : '0',
        overdue: this.overdueOnly ? '1' : null,
      },
      queryParamsHandling: 'merge',
    });
  }

  setStatusFilter(v: StatusFilter): void {
    this.statusFilter = v;
    this.syncQuery();
  }

  setSourceFilter(v: SourceFilter): void {
    this.sourceFilter = v;
    this.syncQuery();
  }

  setAssigneeFilter(v: AssigneeFilter): void {
    this.assigneeFilter = v;
    this.syncQuery();
  }

  setSortMode(v: SortMode): void {
    this.sortMode = v;
    this.syncQuery();
  }

  togglePinHigh(): void {
    this.pinHigh = !this.pinHigh;
    this.syncQuery();
  }

  toggleOverdueOnly(): void {
    this.overdueOnly = !this.overdueOnly;
    this.syncQuery();
  }

  clearFilters(): void {
    this.statusFilter = 'all';
    this.sourceFilter = 'all';
    this.assigneeFilter = 'all';
    this.overdueOnly = false;
    this.syncQuery();
  }

  statusOf(n: NotificationItem): TodoStatus {
    const s = (n.status || 'pending').toLowerCase();
    if (['processed', 'done', 'completed', '已处理', '已完成'].includes(s)) {
      return 'processed';
    }
    if (['processing', 'claimed', '处理中', '已认领'].includes(s)) return 'processing';
    return 'pending';
  }

  isPending(n: NotificationItem): boolean {
    return this.statusOf(n) !== 'processed';
  }

  statusLabel(n: NotificationItem): string {
    switch (this.statusOf(n)) {
      case 'processed':
        return '已处理';
      case 'processing':
        return '处理中';
      default:
        return '待处理';
    }
  }

  isHigh(n: NotificationItem): boolean {
    const level = (n.level || '').toLowerCase();
    return level === 'high' || level === 'urgent' || /高优先级|紧急/.test(n.levelLabel || '');
  }

  levelLabel(n: NotificationItem): string {
    if (n.levelLabel) return n.levelLabel;
    switch ((n.level || '').toLowerCase()) {
      case 'high':
      case 'urgent':
        return '高优先级';
      case 'mid':
      case 'medium':
        return '中优先级';
      case 'low':
        return '低优先级';
      default:
        return n.level || '普通';
    }
  }

  /** 来源归类：优先看后端 source，缺失时用标题兜底。 */
  sourceCategory(n: NotificationItem): Exclude<SourceFilter, 'all'> {
    const fromSource = this.categorize(n.source || '');
    if (fromSource) return fromSource;
    return this.categorize(n.title || '') || 'other';
  }

  private categorize(text: string): Exclude<SourceFilter, 'all'> | null {
    if (/交接/.test(text)) return 'handover';
    if (/访视|随访|问卷/.test(text)) return 'visit';
    if (/核查/.test(text)) return 'check';
    if (/急诊/.test(text)) return 'emergency';
    return null;
  }

  assigneeOf(n: NotificationItem): string {
    return (n.assignee || n.claimedBy || '').trim();
  }

  isOverdue(n: NotificationItem): boolean {
    if (!this.isPending(n)) return false;
    if (typeof n.overdue === 'boolean') return n.overdue;
    const due = Date.parse(n.dueAt || '');
    return !Number.isNaN(due) && due < Date.now();
  }

  claimedByMe(n: NotificationItem): boolean {
    const me = (this.tokens.user?.trueName || '').trim();
    return !!me && (n.claimedBy || '').trim() === me;
  }

  /** 与我相关：责任人或处理人是当前登录医护（姓名或工号匹配）。 */
  isMine(n: NotificationItem): boolean {
    const user = this.tokens.user;
    if (!user) return false;
    const me = [user.trueName, user.loginName]
      .map((v) => (v || '').trim())
      .filter(Boolean);
    return [n.assignee, n.claimedBy, n.processedBy].some((v) => me.includes((v || '').trim()));
  }

  private timeOf(n: NotificationItem): number {
    const t = Date.parse(n.time || '');
    return Number.isNaN(t) ? 0 : t;
  }

  isVisit(n: NotificationItem): boolean {
    return this.sourceCategory(n) === 'visit';
  }

  isHandover(n: NotificationItem): boolean {
    return this.sourceCategory(n) === 'handover';
  }

  askProcess(n: NotificationItem): void {
    this.confirmingProcessId = n.id;
    this.transferOpenId = '';
    this.processError = '';
  }

  cancelProcess(): void { this.confirmingProcessId = ''; }

  process(n: NotificationItem): void {
    if (!this.isPending(n) || this.processingId) return;
    this.confirmingProcessId = '';
    this.processingId = n.id;
    this.processError = '';
    this.api.processNotification(n.id).subscribe({
      next: (res) => {
        this.processingId = '';
        if (res.code === 0) {
          n.status = res.data?.status || 'processed';
          // 处理追踪：后端未回填时用当前医护与当前时间兜底展示。
          if (!n.processedBy) n.processedBy = this.tokens.user?.trueName || '';
          if (!n.processedAt) n.processedAt = new Date().toISOString();
          if (this.pendingCount !== null && this.pendingCount > 0) {
            this.pendingCount -= 1;
          }
        } else {
          this.processError = res.message || '处理失败，请重试';
        }
      },
      error: (err) => {
        this.processingId = '';
        this.processError = err?.error?.message || '处理失败，请检查网络后重试';
      },
    });
  }
  claim(n: NotificationItem): void {
    if (!this.isPending(n) || this.actingId || this.claimedByMe(n)) return;
    this.actingId = n.id;
    this.processError = '';
    this.api.claimNotification(n.id).subscribe({
      next: (res) => {
        this.actingId = '';
        if (res.code === 0) {
          n.claimedBy = res.data?.claimedBy || this.tokens.user?.trueName || n.claimedBy;
          n.claimedAt = res.data?.claimedAt || new Date().toISOString();
          n.assignee = n.claimedBy;
          n.status = res.data?.status || 'processing';
        } else {
          this.processError = res.message || '认领失败，请重试';
        }
      },
      error: (err) => {
        this.actingId = '';
        this.processError = err?.error?.message || '认领失败，请检查网络后重试';
      },
    });
  }

  toggleTransfer(n: NotificationItem): void {
    this.transferOpenId = this.transferOpenId === n.id ? '' : n.id;
    this.confirmingProcessId = '';
    this.transferInvalidId = '';
    this.processError = '';
  }

  transfer(n: NotificationItem): void {
    const over = lengthError(this.transferTo[n.id], 50, '转交接收人');
    if (over) { this.transferInvalidId = n.id; this.processError = over; return; }
    const toStaff = (this.transferTo[n.id] || '').trim();
    if (!toStaff) {
      this.transferInvalidId = n.id;
      this.processError = '请填写接收人姓名后再转交。';
      return;
    }
    if (this.actingId) return;
    this.actingId = n.id;
    this.processError = '';
    this.api.transferNotification(n.id, toStaff).subscribe({
      next: (res) => {
        this.actingId = '';
        if (res.code === 0) {
          n.transferredFrom =
            res.data?.transferredFrom || n.claimedBy || n.assignee || this.tokens.user?.trueName || '';
          n.assignee = res.data?.assignee || toStaff;
          n.claimedBy = '';
          n.claimedAt = '';
          n.status = res.data?.status || 'pending';
          this.transferOpenId = '';
          this.transferTo[n.id] = '';
        } else {
          this.processError = res.message || '转交失败，请重试';
        }
      },
      error: (err) => {
        this.actingId = '';
        this.processError = err?.error?.message || '转交失败，请检查网络后重试';
      },
    });
  }
}
