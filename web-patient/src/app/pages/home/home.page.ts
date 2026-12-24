import { IconComponent } from '../../core/icon.component';
import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, SurgerySummary, Prep } from '../../core/api.service';

@Component({
  selector: 'app-home',
  imports: [DatePipe, RouterLink, RouterLinkActive, IconComponent],
  templateUrl: './home.page.html',
  styleUrl: './home.page.scss',
})
export class HomePage implements OnInit {
  private api = inject(ApiService);

  list: SurgerySummary[] = [];
  prep: Prep | null = null;
  loading = true;
  error = '';

  primary: SurgerySummary | null = null;
  checked: Record<string, boolean> = {};

  ngOnInit(): void { this.load(); }

  load(): void {
    this.loading = true;
    this.error = '';
    this.prep = null;
    this.primary = null;
    this.api.surgeries().subscribe({
      next: (res) => {
        this.loading = false;
        if (res.code !== 0) {
          this.error = res.message;
          return;
        }
        this.list = res.data;
        const primary = this.list.find(
          (s) => s.phase !== 'done' && s.scheduleFlag !== '已完成'
        ) ?? this.list[0];
        this.primary = primary ?? null;
        if (primary) {
          try { this.checked = JSON.parse(localStorage.getItem('prep-notes:' + primary.operId) || '{}'); }
          catch { this.checked = {}; }
          this.api.prep(primary.operId).subscribe({
            next: (p) => {
              if (p.code === 0) this.prep = p.data;
            },
          });
        }
      },
      error: () => {
        this.loading = false;
        this.error = '加载失败';
      },
    });
  }

  toggle(id: string): void {
    if (!this.primary) return;
    this.checked[id] = !this.checked[id];
    localStorage.setItem('prep-notes:' + this.primary.operId, JSON.stringify(this.checked));
  }

  fastingLabel(): string {
    const f = this.prep?.fasting;
    if (!f) return '';
    if (f.foodCutoffPassed && f.waterCutoffPassed) {
      return '禁食禁饮时间已到';
    }
    if (f.foodCutoffPassed) {
      const h = f.hoursUntilNoFood ?? 0;
      const m = f.minutesRemainNoFood ?? 0;
      return `禁食已到 · 距禁饮 ${h} 小时 ${m} 分`;
    }
    const h = f.hoursUntilNoFood ?? 0;
    const m = f.minutesRemainNoFood ?? 0;
    return `距禁食截止 ${h} 小时 ${m} 分`;
  }
}
