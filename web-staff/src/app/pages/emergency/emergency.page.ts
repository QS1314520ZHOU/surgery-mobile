import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService, ScheduleRow } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-emergency',
  imports: [DatePipe, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './emergency.page.html',
  styleUrl: './emergency.page.scss',
})
export class EmergencyPage implements OnInit {
  private api = inject(ApiService);
  list: ScheduleRow[] = [];
  total = 0;

  loading = true;
  error = '';
  private seq = 0;

  ngOnInit(): void { this.load(); }

  load(): void {
    const seq = ++this.seq;
    this.loading = true;
    this.error = '';
    this.api.emergency().subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list || [];
          this.total = res.data.total ?? this.list.length;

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
