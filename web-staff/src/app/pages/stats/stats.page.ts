import { Component, OnInit, inject } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, StatsData } from '../../core/api.service';

@Component({
  selector: 'app-stats',
  imports: [DecimalPipe, RouterLink, RouterLinkActive],
  templateUrl: './stats.page.html',
  styleUrl: './stats.page.scss',
})
export class StatsPage implements OnInit {
  private api = inject(ApiService);
  data: StatsData | null = null;
  error = '';

  ngOnInit(): void {
    this.api.stats().subscribe({
      next: (res) => {
        if (res.code === 0) this.data = res.data;
        else this.error = res.message;
      },
      error: () => (this.error = '加载失败'),
    });
  }

  maxDaily(): number {
    if (!this.data?.dailyVolume?.length) return 1;
    return Math.max(...this.data.dailyVolume.map((d) => d.count), 1);
  }
}
