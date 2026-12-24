import { Injectable, NgZone, inject } from '@angular/core';
import { BehaviorSubject, Subject } from 'rxjs';

/**
 * 全局网络状态：监听浏览器 online/offline 事件。
 * 注意 navigator.onLine 只表示设备有网络连接，不保证能到达院内服务器；
 * 因此横幅文案只提示“可能是旧数据”，不阻断任何操作。
 * 小程序 web-view 中 online/offline 事件支持程度不一，监听失败时静默降级。
 */
@Injectable({ providedIn: 'root' })
export class NetworkService {
  private zone = inject(NgZone);
  readonly online$ = new BehaviorSubject<boolean>(
    typeof navigator === 'undefined' ? true : navigator.onLine !== false
  );
  /** 从离线恢复到在线时发出一次，供根组件提示“可刷新”。 */
  readonly recovered$ = new Subject<void>();

  constructor() {
    if (typeof window === 'undefined') return;
    window.addEventListener('offline', () => this.setOnline(false));
    window.addEventListener('online', () => this.setOnline(true));
  }

  get online(): boolean { return this.online$.value; }

  private setOnline(v: boolean) {
    if (this.online$.value === v) return;
    // 事件可能来自 Zone 外，回到 Zone 内更新以触发横幅渲染。
    this.zone.run(() => {
      this.online$.next(v);
      if (v) this.recovered$.next();
    });
  }
}
