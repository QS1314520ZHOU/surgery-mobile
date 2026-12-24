import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { ActivatedRoute, Router } from '@angular/router';
import { ApiService, RateValue, StatsData, StatsDays, StatsMetric } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-stats',
  imports: [DatePipe, DecimalPipe, BottomNavComponent],
  templateUrl: './stats.page.html',
  styleUrl: './stats.page.scss',
})
export class StatsPage implements OnInit {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);

  data: StatsData | null = null;
  loading = true;
  error = '';
  days: StatsDays = 14;
  readonly dayOptions: { value: StatsDays; label: string }[] = [
    { value: 7, label: '近 7 天' },
    { value: 14, label: '近 14 天' },
    { value: 30, label: '近 30 天' },
  ];
  private seq = 0;

  ngOnInit(): void {
    const raw = Number(this.route.snapshot.queryParamMap.get('days'));
    if (raw === 7 || raw === 14 || raw === 30) this.days = raw;
    this.load();
  }

  setDays(days: StatsDays): void {
    if (days === this.days && this.data) return;
    this.days = days;
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { days: days === 14 ? null : days },
      queryParamsHandling: 'merge',
      replaceUrl: true,
    });
    this.load();
  }

  load(): void {
    const seq = ++this.seq;
    this.loading = true;
    this.error = '';
    this.api.stats(this.days).subscribe({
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

  maxDept(): number {
    if (!this.data?.deptVolume?.length) return 1;
    return Math.max(...this.data.deptVolume.map((d) => d.count), 1);
  }

  /** 指标卡百分比：分母为 0 或 rate 缺失显示「—」，不画假完成率。 */
  metricPercent(m: StatsMetric): string {
    if (!m.denominator) return '—';
    const rate = typeof m.rate === 'number' ? m.rate : (m.numerator ?? 0) / m.denominator;
    const pct = rate <= 1 ? rate * 100 : rate;
    return `${pct.toFixed(1)}%`;
  }

  metricFraction(m: StatsMetric): string {
    if (!m.denominator) return '分母为 0，暂不计算';
    return `${m.numerator ?? 0} / ${m.denominator}`;
  }

  /** 取消原因占比：优先后端 rate，缺失时按取消总数推导。 */
  cancelPercent(rate: number | null | undefined, count: number): string {
    let r: number | null = typeof rate === 'number' ? rate : null;
    if (r === null) {
      const total = (this.data?.cancelReasons || []).reduce((s, c) => s + (c.count || 0), 0);
      r = total > 0 ? count / total : null;
    }
    if (r === null) return '—';
    const pct = r <= 1 ? r * 100 : r;
    return `${pct.toFixed(1)}%`;
  }

  periodLabel(): string {
    const meta = this.data?.meta;
    if (meta?.from && meta?.to) return `${meta.from} 至 ${meta.to}`;
    if (meta?.period) return meta.period;
    return `近 ${meta?.days ?? this.days} 天`;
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
