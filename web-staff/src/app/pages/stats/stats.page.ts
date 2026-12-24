import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { ApiService, RateValue, StatsData } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-stats',
  imports: [DatePipe, DecimalPipe, BottomNavComponent],
  templateUrl: './stats.page.html',
  styleUrl: './stats.page.scss',
})
export class StatsPage implements OnInit {
  private api = inject(ApiService);
  data: StatsData | null = null;
  loading = true;
  error = '';
  private seq = 0;

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    const seq = ++this.seq;
    this.loading = true;
    this.error = '';
    this.api.stats().subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) this.data = res.data;
        else this.error = res.message || '加载失败';
      },
      error: (err) => {
        if (seq !== this.seq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  maxDaily(): number {
    if (!this.data?.dailyVolume?.length) return 1;
    return Math.max(...this.data.dailyVolume.map((d) => d.count), 1);
  }

  /** 将后端 rate（0-1 / 百分比 / 带分子分母对象）统一成百分比文案。 */
  ratePercent(value: RateValue | undefined, fallbackNum: number, fallbackDen: number): string {
    const rate = this.rawRate(value, fallbackNum, fallbackDen);
    if (rate === null) return '—';
    const pct = rate <= 1 ? rate * 100 : rate;
    return `${pct.toFixed(1)}%`;
  }

  rateDetail(value: RateValue | undefined, fallbackNum: number, fallbackDen: number): string {
    let num = fallbackNum;
    let den = fallbackDen;
    if (value && typeof value === 'object') {
      num = value.numerator ?? value.count ?? num;
      den = value.denominator ?? value.total ?? den;
    }
    return den > 0 ? `${num} / ${den}` : '分母为 0，暂不计算';
  }

  private rawRate(value: RateValue | undefined, num: number, den: number): number | null {
    if (typeof value === 'number') return value;
    if (value && typeof value === 'object') {
      if (typeof value.rate === 'number') return value.rate;
      const n = value.numerator ?? value.count;
      const d = value.denominator ?? value.total;
      if (typeof n === 'number' && typeof d === 'number' && d > 0) return n / d;
    }
    return den > 0 ? num / den : null;
  }
}
