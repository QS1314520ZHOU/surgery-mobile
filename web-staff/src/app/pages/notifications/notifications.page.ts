import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService, NotificationItem } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-notifications',
  imports: [DatePipe, RouterLink, BottomNavComponent],
  templateUrl: './notifications.page.html',
  styleUrl: './notifications.page.scss',
})
export class NotificationsPage implements OnInit {
  private api = inject(ApiService);

  list: NotificationItem[] = [];
  pendingCount: number | null = null;
  loading = true;
  error = '';
  processError = '';
  processingId = '';
  private seq = 0;

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    const seq = ++this.seq;
    this.loading = true;
    this.error = '';
    this.api.notifications().subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list || [];
          this.pendingCount =
            res.data.pendingCount ??
            this.list.filter((n) => this.isPending(n)).length;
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

  isPending(n: NotificationItem): boolean {
    const s = (n.status || 'pending').toLowerCase();
    return !['processed', 'done', 'completed', '已处理', '已完成'].includes(s);
  }

  statusLabel(n: NotificationItem): string {
    if (!this.isPending(n)) return '已处理';
    const s = (n.status || '').toLowerCase();
    if (s === 'processing' || s === '处理中') return '处理中';
    return '待处理';
  }

  levelLabel(n: NotificationItem): string {
    if (n.levelLabel) return n.levelLabel;
    switch ((n.level || '').toLowerCase()) {
      case 'high':
      case 'urgent':
        return '高优先级';
      case 'mid':
      case 'medium':
        return '中优先级';
      case 'low':
        return '低优先级';
      default:
        return n.level || '普通';
    }
  }

  isVisit(n: NotificationItem): boolean {
    return /访视|随访|问卷/.test(`${n.source || ''} ${n.title || ''}`);
  }

  isHandover(n: NotificationItem): boolean {
    return /交接/.test(`${n.source || ''} ${n.title || ''}`);
  }

  process(n: NotificationItem): void {
    if (!this.isPending(n) || this.processingId) return;
    this.processingId = n.id;
    this.processError = '';
    this.api.processNotification(n.id).subscribe({
      next: (res) => {
        this.processingId = '';
        if (res.code === 0) {
          n.status = res.data?.status || 'processed';
          if (this.pendingCount !== null && this.pendingCount > 0) {
            this.pendingCount -= 1;
          }
        } else {
          this.processError = res.message || '处理失败，请重试';
        }
      },
      error: (err) => {
        this.processingId = '';
        this.processError = err?.error?.message || '处理失败，请检查网络后重试';
      },
    });
  }
}
