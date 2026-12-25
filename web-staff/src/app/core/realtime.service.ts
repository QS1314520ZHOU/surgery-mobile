import { DestroyRef, Injectable, NgZone, inject } from '@angular/core';
import { BehaviorSubject, Subject, Subscription } from 'rxjs';
import { ApiService, RealtimeEvent } from './api.service';
import { TokenService } from './token.service';
import { formatEmbeddedDates } from './format';

export interface RealtimeToast { id: number; title: string; route: string; }

/**
 * 医护端实时刷新：30 秒轮询 /api/staff/events。
 * 页面可见且在线、已登录时请求；since 用 serverTime 推进；
 * 首次只建立基线并同步待办角标，不弹提示；失败静默退避。
 */
@Injectable({ providedIn: 'root' })
export class RealtimeService {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private zone = inject(NgZone);

  readonly toast$ = new BehaviorSubject<RealtimeToast | null>(null);
  readonly events$ = new Subject<RealtimeEvent[]>();
  readonly pendingCount$ = new BehaviorSubject<number | null>(null);

  private since = '';
  private baselined = false;
  private delay = 30000;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private toastTimer: ReturnType<typeof setTimeout> | null = null;
  private inFlight = false;
  private started = false;
  private pollSub: Subscription | null = null;
  private readonly onVisibility = (): void => {
    if (document.visibilityState === 'visible') this.schedule(800);
  };
  private readonly onOnline = (): void => this.schedule(800);

  constructor() {
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', this.onVisibility);
    }
    if (typeof window !== 'undefined') {
      window.addEventListener('online', this.onOnline);
    }
    // 根单例随应用销毁：解绑监听、停轮询/提示定时器、退订在途请求，避免泄漏。
    inject(DestroyRef).onDestroy(() => {
      if (typeof document !== 'undefined') {
        document.removeEventListener('visibilitychange', this.onVisibility);
      }
      if (typeof window !== 'undefined') {
        window.removeEventListener('online', this.onOnline);
      }
      if (this.timer) clearTimeout(this.timer);
      if (this.toastTimer) clearTimeout(this.toastTimer);
      this.pollSub?.unsubscribe();
    });
  }

  start(): void {
    if (this.started) return;
    this.started = true;
    this.schedule(1500);
  }

  dismissToast(): void {
    this.toast$.next(null);
    if (this.toastTimer) clearTimeout(this.toastTimer);
    this.toastTimer = null;
  }

  private schedule(ms: number): void {
    if (this.timer) clearTimeout(this.timer);
    this.timer = setTimeout(() => this.poll(), ms);
  }

  private poll(): void {
    const hidden = typeof document !== 'undefined' && document.visibilityState !== 'visible';
    const offline = typeof navigator !== 'undefined' && navigator.onLine === false;
    if (hidden || offline || !this.tokens.token || this.inFlight) {
      this.schedule(30000);
      return;
    }
    this.inFlight = true;
    this.pollSub = this.api.events(this.since || undefined).subscribe({
      next: (res) => {
        this.inFlight = false;
        if (res.code !== 0) { this.backoff(); return; }
        this.delay = 30000;
        const data = res.data || {};
        if (data.serverTime) this.since = data.serverTime;
        if (data.pendingCount !== undefined) this.pendingCount$.next(data.pendingCount);
        const events = data.events || [];
        if (this.baselined && events.length) {
          this.zone.run(() => {
            this.events$.next(events);
            const first = events[0];
            this.toast$.next({
              id: Date.now(),
              title: formatEmbeddedDates(first.title || this.defaultTitle(first)),
              route: this.routeOf(first),
            });
            if (this.toastTimer) clearTimeout(this.toastTimer);
            this.toastTimer = setTimeout(() => this.toast$.next(null), 8000);
          });
        }
        this.baselined = true;
        this.schedule(this.delay);
      },
      error: () => { this.inFlight = false; this.backoff(); },
    });
  }

  private backoff(): void {
    this.delay = Math.min(120000, this.delay * 2);
    this.schedule(this.delay);
  }

  private routeOf(e: RealtimeEvent): string {
    const t = (e.type || '').toLowerCase();
    if (/consult|留言/.test(t)) return '/consult-messages';
    if (/handover|交接/.test(t)) return '/handover';
    if (/visit|随访|访视/.test(t)) return '/visits';
    return '/notifications';
  }

  private defaultTitle(e: RealtimeEvent): string {
    const t = (e.type || '').toLowerCase();
    if (/consult/.test(t)) return '有新的患者咨询留言';
    if (/handover/.test(t)) return '有新的交接班待确认';
    return '有新的待办事项';
  }
}
