import { Component, Input, OnDestroy, inject } from '@angular/core';
import { Subscription } from 'rxjs';
import { RealtimeService } from './realtime.service';
import { BadgeLabelPipe } from './format';
import { Router, RouterLink } from '@angular/router';

/**
 * 医护端共享底部导航（需求第 6 节）：
 * 工作台 / 排班 / 患者 / 消息 / 我的。
 * 急诊、质控、助手不占底栏，从工作台快捷入口进入。
 */
@Component({
  selector: 'app-bottom-nav',
  imports: [RouterLink, BadgeLabelPipe],
  template: `
    <nav class="bottom-nav" aria-label="主导航">
      @for (item of items; track item.path) {
        <a
          [routerLink]="item.path"
          [class.active]="isActive(item.path)"
          [attr.aria-current]="isActive(item.path) ? 'page' : null"
        >{{ item.label }}@if (item.path === '/notifications' && pendingCount) {
            <span class="nav-badge" [attr.aria-label]="'待处理 ' + pendingCount + ' 条'">{{ pendingCount | badgeLabel }}</span>
          }</a>
      }
    </nav>
  `,
})
export class BottomNavComponent implements OnDestroy {
  private router = inject(Router);
  private realtime = inject(RealtimeService);
  pendingCount: number | null = null;
  private subs = new Subscription();

  constructor() {
    this.realtime.start();
    this.subs.add(this.realtime.pendingCount$.subscribe(n => (this.pendingCount = n)));
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
  }

  /** 详情页等子页面可显式指定归属，如患者详情传 active="/patients"。 */
  @Input() active = '';

  readonly items = [
    { path: '/', label: '工作台' },
    { path: '/schedule', label: '排班' },
    { path: '/patients', label: '患者' },
    { path: '/notifications', label: '消息' },
    { path: '/my-cases', label: '我的' },
  ];

  isActive(path: string): boolean {
    if (this.active) return this.active === path;
    const current = this.router.url.split(/[?#]/)[0] || '/';
    if (path === '/') return current === '/';
    return current === path || current.startsWith(path + '/');
  }
}
