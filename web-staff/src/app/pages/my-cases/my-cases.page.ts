import { Component, OnInit, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ApiService, ScheduleRow } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { InitialLabelPipe, ListDatePipe, RoomShortPipe } from '../../core/format';
import { cacheGet, cacheSet } from '../../core/page-cache';

@Component({
  selector: 'app-my-cases',
  imports: [InitialLabelPipe, ListDatePipe, RoomShortPipe, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './my-cases.page.html',
  styleUrl: './my-cases.page.scss',
})
export class MyCasesPage implements OnInit {
  private api = inject(ApiService);
  list: ScheduleRow[] = [];
  total = 0;
  staffName = '';
  loading = true;
  error = '';
  private seq = 0;

  ngOnInit(): void {
    const cached = cacheGet<{ list: ScheduleRow[]; total: number; staffName: string }>('my-cases');
    if (cached) { this.list = cached.list; this.total = cached.total; this.staffName = cached.staffName; }
    this.load();
  }

  load(): void {
    const seq = ++this.seq;
    this.loading = true;
    this.error = '';
    this.api.myCases().subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list || [];
          this.total = res.data.total ?? this.list.length;
          this.staffName = res.data.staffName || '';
          cacheSet('my-cases', { list: this.list, total: this.total, staffName: this.staffName });
        } else this.error = res.message || '加载失败';
      },
      error: (err) => {
        if (seq !== this.seq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  sexLabel(s: ScheduleRow): string {
    if (s.sex === 'female' || s.sex === '女') return '女';
    if (s.sex === 'male' || s.sex === '男') return '男';
    return '';
  }
}
