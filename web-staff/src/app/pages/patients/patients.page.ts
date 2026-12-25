import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiService, PatientRow } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { ListDatePipe, RoomShortPipe, lengthError } from '../../core/format';
import { cacheGet, cacheSet } from '../../core/page-cache';

@Component({
  selector: 'app-patients',
  imports: [ListDatePipe, RoomShortPipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './patients.page.html',
})
export class PatientsPage implements OnInit, OnDestroy {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);

  q = '';
  /** 助手页 AI 总览带入的目标区块（checklist/visit），选患者后透传详情页定位。 */
  aiTarget = '';
  list: PatientRow[] = [];
  total = 0;
  loading = true;
  error = '';
  private seq = 0;
  private timer: ReturnType<typeof setTimeout> | null = null;

  ngOnInit(): void {
    this.q = this.route.snapshot.queryParamMap.get('q') || '';
    const ai = this.route.snapshot.queryParamMap.get('ai');
    this.aiTarget = ai === 'checklist' || ai === 'visit' ? ai : '';
    const cached = cacheGet<{ list: PatientRow[]; total: number }>(`patients:${this.q.trim()}`);
    if (cached) { this.list = cached.list; this.total = cached.total; }
    this.load();
  }

  ngOnDestroy(): void {
    if (this.timer) clearTimeout(this.timer);
  }

  onQueryChange(): void {
    if (this.timer) clearTimeout(this.timer);
    this.timer = setTimeout(() => this.syncQuery(), 400);
  }

  private syncQuery(): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      replaceUrl: true,
      queryParams: { q: this.q.trim() || null },
      queryParamsHandling: 'merge',
    });
  }

  search(): void {
    const over = lengthError(this.q, 100, '搜索关键词');
    if (over) { this.error = over; return; }
    this.syncQuery();
    this.load();
  }

  load(): void {
    const seq = ++this.seq;
    const q = this.q.trim();
    const cached = cacheGet<{ list: PatientRow[]; total: number }>(`patients:${q}`);
    if (cached) { this.list = cached.list; this.total = cached.total; }
    this.loading = true;
    this.error = '';
    this.api.patients(q).subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list || [];
          this.total = res.data.total ?? this.list.length;
          cacheSet(`patients:${q}`, { list: this.list, total: this.total });
        } else {
          this.error = res.message || '加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.seq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  sexLabel(p: PatientRow): string {
    if (p.sex === 'female' || p.sex === '女') return '女';
    if (p.sex === 'male' || p.sex === '男') return '男';
    return '';
  }
}
