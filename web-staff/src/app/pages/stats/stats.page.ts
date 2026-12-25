import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { ApiService, QualityIssue, RateValue, StatsData, StatsDays, StatsMetric } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-stats',
  imports: [DatePipe, DecimalPipe, FormsModule, BottomNavComponent, IconComponent],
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

  // 质控整改闭环
  issues: QualityIssue[] = [];
  issuesLoading = true;
  issuesError = '';
  issueStatus = 'all';
  readonly issueFilters = [
    { value: 'all', label: '全部' },
    { value: 'open', label: '待整改' },
    { value: 'pending_review', label: '待复核' },
    { value: 'closed', label: '已关闭' },
  ];
  newIssue = { title: '', category: '', description: '', assignee: '' };
  creatingIssue = false;
  issueDrafts: Record<string, string> = {};
  issueSubmittingId = '';
  issueFeedback = '';
  issueActionError = '';
  private issueSeq = 0;

  ngOnInit(): void {
    const raw = Number(this.route.snapshot.queryParamMap.get('days'));
    if (raw === 7 || raw === 14 || raw === 30) this.days = raw;
    this.load();
    this.loadIssues();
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

  // ---- 手术间利用率 / 趋势 ----
  turnoverLabel(v: number | null | undefined): string {
    return typeof v === 'number' ? `${v.toFixed(0)} 分钟` : '—';
  }

  private trendPct(v: number | null | undefined): number | null {
    if (typeof v !== 'number') return null;
    return v <= 1 ? v * 100 : v;
  }

  /** 趋势折线分段：null（分母为 0）处断点，不连假线。viewBox 0 0 100 40。 */
  trendSegments(key: 'urgentRate' | 'documentRate'): string[] {
    const trend = this.data?.trend || [];
    if (trend.length < 2) return [];
    const segments: string[] = [];
    let current: string[] = [];
    trend.forEach((t, i) => {
      const pct = this.trendPct(t[key]);
      if (pct === null) {
        if (current.length > 1) segments.push(current.join(' '));
        current = [];
        return;
      }
      const x = (i / (trend.length - 1)) * 96 + 2;
      const y = 38 - (Math.min(pct, 100) / 100) * 34;
      current.push(`${x.toFixed(1)},${y.toFixed(1)}`);
    });
    if (current.length > 1) segments.push(current.join(' '));
    return segments;
  }

  trendPointLabel(v: number | null | undefined): string {
    const pct = this.trendPct(v);
    return pct === null ? '—' : `${pct.toFixed(1)}%`;
  }

  // ---- 质控整改 ----
  loadIssues(): void {
    const seq = ++this.issueSeq;
    this.issuesLoading = true;
    this.issuesError = '';
    this.api.qualityIssues(this.issueStatus).subscribe({
      next: (res) => {
        if (seq !== this.issueSeq) return;
        this.issuesLoading = false;
        if (res.code === 0) this.issues = res.data.list || [];
        else this.issuesError = res.message || '整改问题加载失败';
      },
      error: (err) => {
        if (seq !== this.issueSeq) return;
        this.issuesLoading = false;
        this.issuesError = err?.error?.message || '整改问题加载失败，请重试';
      },
    });
  }

  setIssueStatus(value: string): void {
    if (this.issueStatus === value) return;
    this.issueStatus = value;
    this.loadIssues();
  }

  issueStatusLabel(issue: QualityIssue): string {
    const s = (issue.status || 'open').toLowerCase();
    if (['closed', 'done', '已关闭'].includes(s)) return '已关闭';
    if (['pending_review', 'rectified', '待复核'].includes(s)) return '待复核';
    if (['reopened', 'reopen', '已退回'].includes(s)) return '已退回整改';
    if (['rectifying', '整改中'].includes(s)) return '整改中';
    return '待整改';
  }

  isIssueClosed(issue: QualityIssue): boolean {
    return this.issueStatusLabel(issue) === '已关闭';
  }

  canReview(issue: QualityIssue): boolean {
    return this.issueStatusLabel(issue) === '待复核';
  }

  createIssue(): void {
    if (this.creatingIssue) return;
    const title = this.newIssue.title.trim();
    if (!title) {
      this.issueActionError = '请填写质控问题标题。';
      return;
    }
    if (!this.newIssue.assignee.trim()) {
      this.issueActionError = '请填写整改责任人。';
      return;
    }
    this.creatingIssue = true;
    this.issueActionError = '';
    this.issueFeedback = '';
    this.api
      .createQualityIssue({
        title,
        assignee: this.newIssue.assignee.trim(),
        metricKey: this.newIssue.category.trim() || undefined,
        detail: this.newIssue.description.trim() || undefined,
      })
      .subscribe({
        next: (res) => {
          this.creatingIssue = false;
          if (res.code === 0) {
            this.newIssue = { title: '', category: '', description: '', assignee: '' };
            this.issueFeedback = '质控问题已登记，等待整改。';
            this.loadIssues();
          } else {
            this.issueActionError = res.message || '登记失败，请重试';
          }
        },
        error: (err) => {
          this.creatingIssue = false;
          this.issueActionError = err?.error?.message || '登记失败，请检查网络后重试';
        },
      });
  }

  rectify(issue: QualityIssue): void {
    if (this.issueSubmittingId) return;
    const note = (this.issueDrafts[issue.id] || '').trim();
    if (!note) {
      this.issueActionError = '请填写整改说明后再提交。';
      return;
    }
    this.issueSubmittingId = issue.id;
    this.issueActionError = '';
    this.issueFeedback = '';
    this.api.rectifyQualityIssue(issue.id, note).subscribe({
      next: (res) => {
        this.issueSubmittingId = '';
        if (res.code === 0) {
          issue.status = res.data?.status || 'pending_review';
          issue.rectifyNote = res.data?.rectifyNote || note;
          issue.rectifiedBy = res.data?.rectifiedBy || issue.rectifiedBy;
          issue.rectifiedAt = res.data?.rectifiedAt || new Date().toISOString();
          this.issueDrafts[issue.id] = '';
          this.issueFeedback = '整改已提交，等待复核。';
        } else {
          this.issueActionError = res.message || '整改提交失败，请重试';
        }
      },
      error: (err) => {
        this.issueSubmittingId = '';
        this.issueActionError = err?.error?.message || '整改提交失败，请检查网络后重试';
      },
    });
  }

  reviewIssue(issue: QualityIssue, result: 'closed' | 'reopen'): void {
    if (this.issueSubmittingId) return;
    const comment = (this.issueDrafts[issue.id] || '').trim();
    if (result === 'reopen' && !comment) {
      this.issueActionError = '退回整改时请填写复核意见。';
      return;
    }
    this.issueSubmittingId = issue.id;
    this.issueActionError = '';
    this.issueFeedback = '';
    this.api.reviewQualityIssue(issue.id, result, comment).subscribe({
      next: (res) => {
        this.issueSubmittingId = '';
        if (res.code === 0) {
          issue.status = res.data?.status || (result === 'closed' ? 'closed' : 'reopened');
          issue.reviewComment = res.data?.reviewComment || comment;
          issue.reviewedBy = res.data?.reviewedBy || issue.reviewedBy;
          issue.reviewedAt = res.data?.reviewedAt || new Date().toISOString();
          this.issueDrafts[issue.id] = '';
          this.issueFeedback = result === 'closed' ? '复核通过，问题已关闭。' : '已退回整改。';
        } else {
          this.issueActionError = res.message || '复核提交失败，请重试';
        }
      },
      error: (err) => {
        this.issueSubmittingId = '';
        this.issueActionError = err?.error?.message || '复核提交失败，请检查网络后重试';
      },
    });
  }
}
