import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { AfterViewInit, Component, OnDestroy, OnInit, inject } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiService, ScheduleRow, TodaySummary } from '../../core/api.service';
import { TokenService } from '../../core/token.service';
import { DayLabelPipe, ListDatePipe, RoomLabelPipe, TimeLabelPipe, formatDay, formatEmbeddedDates, parseDateValue, roomLabel } from '../../core/format';
import { aiIssueTypeLabel, aiModeLabel, copyAiText } from '../../core/ai-draft';
import { cacheGet, cacheSet } from '../../core/page-cache';

@Component({
  selector: 'app-schedule',
  imports: [DayLabelPipe, ListDatePipe, RoomLabelPipe, TimeLabelPipe, NgTemplateOutlet, FormsModule, RouterLink, IconComponent, BottomNavComponent],
  templateUrl: './schedule.page.html',
})
export class SchedulePage implements OnInit, AfterViewInit, OnDestroy {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);

  filter = '全部';
  room = '';
  view: 'list' | 'room' | 'timeline' = 'list';
  query = '';
  readonly filters = ['全部', '进行中', '待接', '已完成', '急诊'];

  date = '';
  list: ScheduleRow[] = [];
  total = 0;
  summary: TodaySummary | null = null;
  loading = true;
  error = '';
  user = this.tokens.user;

  // AI 排班冲突解释：issues 列表 + 草稿，仅提示人工核对
  aiExplain: {
    mode: string; model: string; note: string; dateText: string;
    issues: { type: string; roomText: string; detail: string }[]; draft: string;
  } | null = null;
  aiBusy = false;
  aiError = '';
  aiFeedback = '';

  private loadSeq = 0;
  private queryTimer: ReturnType<typeof setTimeout> | null = null;
  private scrollTimer: ReturnType<typeof setTimeout> | null = null;

  get todayStr(): string {
    const d = new Date();
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  }

  get isToday(): boolean {
    return this.date === this.todayStr;
  }

  /** 手术间筛选胶囊：从当前列表派生，避免写死手术间编号。 */
  get rooms(): string[] {
    const set = new Set<string>();
    for (const s of this.list) {
      const r = (s.operRoom ?? '').toString().trim();
      if (r) set.add(r);
    }
    return [...set].sort((a, b) =>
      a.localeCompare(b, 'zh-CN', { numeric: true })
    );
  }

  get visible(): ScheduleRow[] {
    const q = this.query.trim().toLowerCase();
    return this.list.filter((s) => {
      const phase = s.phaseLabel || s.scheduleFlag || '';
      const matchesStatus =
        this.filter === '全部' ||
        (this.filter === '急诊'
          ? !!s.urgent
          : this.filter === '待接'
            ? !['进行中', '已完成'].includes(phase)
            : phase === this.filter);
      const matchesRoom =
        !this.room || (s.operRoom ?? '').toString().trim() === this.room;
      const matchesQuery =
        !q ||
        [s.name, s.operName, s.operRoom, s.srcDeptName].some((v) =>
          v?.toString().toLowerCase().includes(q)
        );
      return matchesStatus && matchesRoom && matchesQuery;
    });
  }

  /**
   * 按手术间分组（时间轴视图）：组内按计划时间排序，
   * 无计划时间的排在组末。分组头统计台次与进行中数。
   */
  get grouped(): { room: string; rows: ScheduleRow[]; inProgress: number; conflicts: number }[] {
    const map = new Map<string, ScheduleRow[]>();
    for (const s of this.visible) {
      const r = (s.operRoom ?? '').toString().trim() || '未分配';
      const rows = map.get(r) || [];
      rows.push(s);
      map.set(r, rows);
    }
    return [...map.entries()]
      .sort(([a], [b]) => a.localeCompare(b, 'zh-CN', { numeric: true }))
      .map(([room, rows]) => {
        const sorted = [...rows].sort((a, b) => this.planTimeOf(a) - this.planTimeOf(b));
        return {
          room,
          rows: sorted,
          inProgress: sorted.filter((s) => (s.phaseLabel || s.scheduleFlag) === '进行中').length,
          conflicts: sorted.filter((s) => this.conflictNote(s)).length,
        };
      });
  }

  /**
   * 计划冲突提示：同手术间与上一台未完成手术的计划时间差 < 30 分钟。
   * 按全天排班（不受当前筛选影响）推算，仅提示人工核对，不下临床结论。
   * 返回 operId -> 提示文案。
   */
  private conflictCache: {
    list: ScheduleRow[];
    notes: Map<string, string>;
    overlaps: Map<string, number>;
  } | null = null;

  private get conflictNotes(): Map<string, string> {
    if (this.conflictCache?.list === this.list) return this.conflictCache.notes;
    const notes = new Map<string, string>();
    const overlaps = new Map<string, number>();
    const byRoom = new Map<string, ScheduleRow[]>();
    for (const s of this.list) {
      if (this.isCancelled(s) || !s.planTime) continue;
      const r = (s.operRoom ?? '').toString().trim();
      if (!r) continue;
      const rows = byRoom.get(r) || [];
      rows.push(s);
      byRoom.set(r, rows);
    }
    for (const rows of byRoom.values()) {
      const sorted = [...rows].sort((a, b) => this.planTimeOf(a) - this.planTimeOf(b));
      let lastUnfinished: ScheduleRow | null = null;
      for (const s of sorted) {
        if (lastUnfinished) {
          const gapMin = Math.round((this.planTimeOf(s) - this.planTimeOf(lastUnfinished)) / 60000);
          if (gapMin < 30) {
            if (gapMin < 0) overlaps.set(s.operId, -gapMin);
            else if (gapMin === 0) overlaps.set(s.operId, 0);
            notes.set(
              s.operId,
              gapMin < 0
                ? `与上一台计划时间重叠约 ${-gapMin} 分钟`
                : gapMin === 0
                  ? '与上一台计划时刻相同（重叠）'
                  : `与上一台计划间隔约 ${gapMin} 分钟`
            );
          }
        }
        if (!this.isDone(s)) lastUnfinished = s;
      }
    }
    this.conflictCache = { list: this.list, notes, overlaps };
    return notes;
  }

  conflictNote(s: ScheduleRow): string {
    return this.conflictNotes.get(s.operId) || '';
  }

  /** 计划时刻重叠分钟数（>=0 为重叠，null 为仅间隔过短或无冲突）。 */
  overlapMinutes(s: ScheduleRow): number | null {
    void this.conflictNotes; // 确保缓存已计算
    const v = this.conflictCache?.overlaps.get(s.operId);
    return v === undefined ? null : v;
  }

  isOverlap(s: ScheduleRow): boolean {
    return this.overlapMinutes(s) !== null;
  }

  overlapLabel(s: ScheduleRow): string {
    const m = this.overlapMinutes(s);
    if (m === null) return '';
    return m === 0 ? '时刻重叠' : `重叠 ${m} 分钟`;
  }

  /** 今日时间轴当前时间线位置（百分比）；非今日或超出轴范围返回 null。 */
  get nowLeft(): number | null {
    if (!this.isToday) return null;
    const now = new Date();
    const hour = now.getHours() + now.getMinutes() / 60;
    const { startHour, endHour } = this.timelineRange;
    if (hour < startHour || hour > endHour) return null;
    return this.tickLeft(hour);
  }

  get nowLabel(): string {
    const now = new Date();
    return `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`;
  }

  private planTimeOf(s: ScheduleRow): number {
    return parseDateValue(s.planTime)?.date.getTime() ?? Number.MAX_SAFE_INTEGER;
  }

  private isDone(s: ScheduleRow): boolean {
    return (s.phaseLabel || s.scheduleFlag || '') === '已完成';
  }

  private isCancelled(s: ScheduleRow): boolean {
    return /取消/.test(`${s.phaseLabel || ''} ${s.scheduleFlag || ''}`);
  }


  /** 时间轴轴范围：覆盖可见排班计划时刻，前后各留 1 小时，至少 4 小时跨度。 */
  get timelineRange(): { startHour: number; endHour: number } {
    const hours = this.visible
      .map((s) => parseDateValue(s.planTime)?.date.getTime())
      .filter((t): t is number => t != null)
      .map((t) => new Date(t).getHours() + new Date(t).getMinutes() / 60);
    if (!hours.length) return { startHour: 7, endHour: 19 };
    let start = Math.max(0, Math.floor(Math.min(...hours)) - 1);
    let end = Math.min(24, Math.ceil(Math.max(...hours)) + 2);
    if (end - start < 4) end = Math.min(24, start + 4);
    return { startHour: start, endHour: end };
  }

  get timelineTicks(): number[] {
    const { startHour, endHour } = this.timelineRange;
    const ticks: number[] = [];
    for (let h = startHour; h <= endHour; h += 2) ticks.push(h);
    if (ticks[ticks.length - 1] !== endHour) ticks.push(endHour);
    return ticks;
  }

  tickLabel(hour: number): string {
    return `${String(hour).padStart(2, '0')}:00`;
  }

  tickLeft(hour: number): number {
    const { startHour, endHour } = this.timelineRange;
    return ((hour - startHour) / (endHour - startHour)) * 100;
  }

  /** 无时长数据：条为固定宽度，左边缘对齐计划时刻。 */
  barLeft(s: ScheduleRow): number {
    const t = parseDateValue(s.planTime)?.date.getTime();
    if (t == null) return 0;
    const d = new Date(t);
    const hour = d.getHours() + d.getMinutes() / 60;
    return Math.min(96, Math.max(0, this.tickLeft(hour)));
  }

  get unscheduled(): ScheduleRow[] {
    return this.visible.filter((s) => !parseDateValue(s.planTime));
  }

  ngOnInit(): void {
    const qp = this.route.snapshot.queryParamMap;
    this.date = qp.get('date') || this.todayStr;
    const f = qp.get('filter');
    if (f && this.filters.includes(f)) this.filter = f;
    this.room = qp.get('room') || '';
    const viewParam = qp.get('view');
    if (viewParam === 'room' || viewParam === 'timeline') this.view = viewParam;
    this.query = qp.get('q') || '';
    const cached = cacheGet<{ list: ScheduleRow[]; total: number; summary: TodaySummary | null }>(`schedule:${this.date}`);
    if (cached) { this.list = cached.list; this.total = cached.total; this.summary = cached.summary; }
    this.load();
  }

  ngAfterViewInit(): void {
    // 从底部导航「排班」进入时，直接定位到排班列表区。
    if (this.router.url.split(/[?#]/)[0] === '/schedule') {
      this.scrollTimer = setTimeout(() => this.scrollToSchedule(), 60);
    }
  }

  ngOnDestroy(): void {
    if (this.queryTimer) clearTimeout(this.queryTimer);
    if (this.scrollTimer) clearTimeout(this.scrollTimer);
  }

  scrollToSchedule(): void {
    document
      .getElementById('schedule-list')
      ?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  /** 日期/状态/手术间/关键词写入 queryParams，刷新或从详情返回不丢筛选。 */
  private syncQuery(): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      replaceUrl: true,
      queryParams: {
        date: this.date !== this.todayStr ? this.date : null,
        filter: this.filter !== '全部' ? this.filter : null,
        room: this.room || null,
        view: this.view !== 'list' ? this.view : null,
        q: this.query.trim() || null,
      },
      queryParamsHandling: 'merge',
    });
  }

  setFilter(f: string, scroll = false): void {
    this.filter = f;
    this.syncQuery();
    if (scroll) this.scrollToSchedule();
  }

  setView(v: 'list' | 'room' | 'timeline'): void {
    this.view = v;
    this.syncQuery();
  }

  setRoom(r: string): void {
    this.room = r;
    this.syncQuery();
  }

  onQueryChange(): void {
    if (this.queryTimer) clearTimeout(this.queryTimer);
    this.queryTimer = setTimeout(() => this.syncQuery(), 400);
  }

  onDateChange(): void {
    this.markAiExplainStale();
    this.syncQuery();
    this.load();
  }

  goToday(): void {
    this.date = this.todayStr;
    this.markAiExplainStale();
    this.syncQuery();
    this.load();
  }

  /** 日期切换后旧解释仍保留但明确标注为此前日期，避免误读为当前日期结论。 */
  private markAiExplainStale(): void {
    if (!this.aiExplain) return;
    this.aiError = '';
    this.aiFeedback = `日期已切换，下方为 ${this.aiExplain.dateText} 的解释，请按当前所选日期重新生成。`;
  }

  clearFilters(): void {
    this.filter = '全部';
    this.room = '';
    this.query = '';
    this.syncQuery();
  }

  load(): void {
    const seq = ++this.loadSeq;
    const selected = this.date;
    const cached = cacheGet<{ list: ScheduleRow[]; total: number; summary: TodaySummary | null }>(`schedule:${selected}`);
    if (cached) { this.list = cached.list; this.total = cached.total; this.summary = cached.summary; }
    this.loading = true;
    this.error = '';
    if (selected !== this.todayStr) {
      this.summary = null;
      this.api.schedule(selected).subscribe({
        next: (res) => {
          if (seq !== this.loadSeq) return;
          this.loading = false;
          if (res.code === 0) {
            this.list = res.data.list || [];
            this.total = res.data.total ?? this.list.length;
            cacheSet(`schedule:${selected}`, { list: this.list, total: this.total, summary: null });
          } else {
            this.error = res.message || '加载失败';
          }
        },
        error: (err) => {
          if (seq !== this.loadSeq) return;
          this.loading = false;
          this.error = err?.error?.message || '加载失败，请检查网络后重试';
        },
      });
      return;
    }
    this.api.today().subscribe({
      next: (res) => {
        if (seq !== this.loadSeq) return;
        this.loading = false;
        if (res.code === 0) {
          this.summary = res.data;
          this.list = res.data.list || [];
          this.total = res.data.total;
          cacheSet(`schedule:${selected}`, { list: this.list, total: this.total, summary: this.summary });
        } else {
          this.error = res.message || '加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.loadSeq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  /** completionRate 后端即百分比数值（0-100），只收一位小数，不再放大。 */
  completionLabel(rate: number | null | undefined): string {
    return typeof rate === 'number' && Number.isFinite(rate) ? `${rate.toFixed(1)}%` : '—';
  }

  percentWidth(rate: number): number {
    return typeof rate === 'number' && Number.isFinite(rate)
      ? Math.min(100, Math.max(0, rate)) : 0;
  }

  aiModeText(): string {
    if (!this.aiExplain) return '';
    return aiModeLabel(this.aiExplain.mode) +
      (this.aiExplain.mode === 'llm' && this.aiExplain.model ? ` · ${this.aiExplain.model}` : '');
  }

  /** AI 排班冲突解释：按当前所选日期生成，人工核对为准。 */
  genAiExplain(): void {
    if (this.aiBusy) return;
    const date = (this.date || '').trim();
    if (!date) {
      // 后端 date 可选默认今日，但本页口径为「所选日期」，空日期不静默按今日生成
      this.aiFeedback = '';
      this.aiError = '请先选择排班日期，再生成冲突解释。';
      return;
    }
    this.aiBusy = true;
    this.aiError = '';
    this.aiFeedback = '';
    this.api.aiScheduleExplain(date).subscribe({
      next: (res) => {
        this.aiBusy = false;
        if (res.code !== 0) {
          this.aiError = res.message || '排班解释生成失败，已有解释已保留，请重试';
          return;
        }
        const r = res.data || {};
        const issues = (r.issues || []).map((it) => ({
          type: aiIssueTypeLabel(it?.type),
          roomText: roomLabel(it?.roomName, '手术间未记录'),
          detail: formatEmbeddedDates(it?.detail || ''),
        }));
        const draft = (r.draftText || '').trim() ||
          issues.map((it) => `${it.roomText} · ${it.type}${it.detail ? `：${it.detail}` : ''}`).join('\n');
        this.aiExplain = {
          mode: r.mode || '', model: r.model || '',
          note: formatEmbeddedDates(r.note || ''),
          dateText: formatDay(r.date || date), issues, draft,
        };
        this.aiFeedback = issues.length || draft
          ? '排班解释已生成，请结合排班人工核对。'
          : '未生成排班解释，该日排班可能暂无数据。';
      },
      error: (err) => {
        this.aiBusy = false;
        this.aiError = err?.error?.message || '排班解释生成失败，已有解释已保留，请检查网络后重试';
      },
    });
  }

  async copyAiExplain(): Promise<void> {
    const ok = await copyAiText(this.aiExplain?.draft || '');
    this.aiFeedback = ok ? '排班解释已复制。' : '复制失败，请长按或选中文本手动复制。';
    if (ok) this.aiError = '';
  }

  logout(): void {
    this.tokens.clear();
    location.href = '/login';
  }
}
