import { IconComponent } from '../../core/icon.component';
import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, ScheduleRow, TodaySummary } from '../../core/api.service';
import { TokenService } from '../../core/token.service';

@Component({
  selector: 'app-schedule',
  imports: [DatePipe, FormsModule, RouterLink, RouterLinkActive, IconComponent],
  templateUrl: './schedule.page.html',
  styleUrl: './schedule.page.scss',
})
export class SchedulePage implements OnInit {
  private api = inject(ApiService);
  private tokens = inject(TokenService);

  filter = '全部';
  query = '';
  filters = ['全部', '进行中', '待接', '已完成', '急诊'];
  get visible(): ScheduleRow[] {
    const q = this.query.trim().toLowerCase();
    return this.list.filter(s => {
      const phase = s.phaseLabel || s.scheduleFlag || '';
      const matches = this.filter === '全部' || (this.filter === '急诊' ? s.urgent :
        this.filter === '待接' ? !['进行中', '已完成'].includes(phase) : phase === this.filter);
      return matches && (!q || [s.name, s.operName, s.operRoom, s.srcDeptName].some(v => v?.toLowerCase().includes(q)));
    });
  }
  date = '';
  list: ScheduleRow[] = [];
  total = 0;
  summary: TodaySummary | null = null;
  loading = true;
  error = '';
  user = this.tokens.user;

  ngOnInit(): void {
    const d = new Date();
    this.date = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
    this.load();
  }

  load(): void {
    this.loading = true;
    this.error = '';
    const selected = this.date;
    const today = new Date();
    const localToday = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
    if (selected !== localToday) {
      this.summary = null;
      this.list = [];
      this.total = 0;
      this.api.schedule(selected).subscribe({
        next: res => {
          if (this.date !== selected) return;
          this.loading = false;
          if (res.code === 0) { this.list = res.data.list || []; this.total = res.data.total; }
          else this.error = res.message;
        },
        error: () => { if (this.date === selected) { this.loading = false; this.error = '加载失败'; } }
      });
      return;
    }
    this.api.today().subscribe({
      next: (res) => {
        if (this.date !== selected) return;
        this.loading = false;
        if (res.code === 0) {
          this.summary = res.data;
          this.list = res.data.list || [];
          this.total = res.data.total;
        } else {
          this.error = res.message;
        }
      },
      error: (err) => {
        this.loading = false;
        this.error = err?.error?.message || '加载失败';
      },
    });
  }

  logout(): void {
    this.tokens.clear();
    location.href = '/login';
  }
}
