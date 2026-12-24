import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { AfterViewInit, Component, OnDestroy, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiService, ScheduleRow, TodaySummary } from '../../core/api.service';
import { TokenService } from '../../core/token.service';

@Component({
  selector: 'app-schedule',
  imports: [DatePipe, FormsModule, RouterLink, IconComponent, BottomNavComponent],
  templateUrl: './schedule.page.html',
  styleUrl: './schedule.page.scss',
})
export class SchedulePage implements OnInit, AfterViewInit, OnDestroy {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);

  filter = '全部';
  room = '';
  query = '';
  readonly filters = ['全部', '进行中', '待接', '已完成', '急诊'];

  date = '';
  list: ScheduleRow[] = [];
  total = 0;
  summary: TodaySummary | null = null;
  loading = true;
  error = '';
  user = this.tokens.user;

  private loadSeq = 0;
  private queryTimer: ReturnType<typeof setTimeout> | null = null;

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

  ngOnInit(): void {
    const qp = this.route.snapshot.queryParamMap;
    this.date = qp.get('date') || this.todayStr;
    const f = qp.get('filter');
    if (f && this.filters.includes(f)) this.filter = f;
    this.room = qp.get('room') || '';
    this.query = qp.get('q') || '';
    this.load();
  }

  ngAfterViewInit(): void {
    // 从底部导航「排班」进入时，直接定位到排班列表区。
    if (this.router.url.split(/[?#]/)[0] === '/schedule') {
      setTimeout(() => this.scrollToSchedule(), 60);
    }
  }

  ngOnDestroy(): void {
    if (this.queryTimer) clearTimeout(this.queryTimer);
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

  setRoom(r: string): void {
    this.room = r;
    this.syncQuery();
  }

  onQueryChange(): void {
    if (this.queryTimer) clearTimeout(this.queryTimer);
    this.queryTimer = setTimeout(() => this.syncQuery(), 400);
  }

  onDateChange(): void {
    this.syncQuery();
    this.load();
  }

  goToday(): void {
    this.date = this.todayStr;
    this.syncQuery();
    this.load();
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

  logout(): void {
    this.tokens.clear();
    location.href = '/login';
  }
}
