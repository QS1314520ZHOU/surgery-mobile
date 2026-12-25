import { Injectable, NgZone, inject } from '@angular/core';
import { BehaviorSubject, Subject } from 'rxjs';
import { ApiService, RealtimeEvent } from './api.service';
import { TokenService } from './token.service';
import { UnreadService } from './unread.service';

export interface RealtimeToast { id: number; title: string; route: string; }

/**
 * 患者端实时刷新：30 秒轮询 /api/patient/events。
 * - 仅页面可见且在线、已绑定时请求；离线/后台暂停，恢复后尽快补拉。
 * - since 用服务端 serverTime 推进，避免本机时钟偏差漏事件。
 * - 首次成功只建立基线（更新未读角标），不弹提示，避免打开即刷屏。
 * - 失败静默退避（30s → 60s → 120s 上限），不打扰用户。
 */
@Injectable({ providedIn: 'root' })
export class RealtimeService {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private unread = inject(UnreadService);
  private zone = inject(NgZone);

  readonly toast$ = new BehaviorSubject<RealtimeToast | null>(null);
  /** 新事件批次，供消息/留言页自动刷新。 */
  readonly events$ = new Subject<RealtimeEvent[]>();

  private since = 0;
  private baselined = false;
  private delay = 30000;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private toastTimer: ReturnType<typeof setTimeout> | null = null;
  private inFlight = false;
  private started = false;

  constructor() {
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', () => {
        if (document.visibilityState === 'visible') this.schedule(800);
      });
    }
    if (typeof window !== 'undefined') {
      window.addEventListener('online', () => this.schedule(800));
    }
  }

  start(): void {
    if (this.started) return;
    this.started = true;
    this.schedule(1500);
  }

  dismissToast(): void {
    this.toast$.next(null);
    if (this.toastTimer) clearTimeout(this.toastTimer);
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
    this.api.events(this.since || undefined).subscribe({
      next: (res) => {
        this.inFlight = false;
        if (res.code !== 0) { this.backoff(); return; }
        this.delay = 30000;
        const data = res.data || {};
        if (data.serverTime) this.since = data.serverTime;
        if (data.unreadCount !== undefined) this.unread.set(data.unreadCount);
        const events = data.events || [];
        if (this.baselined && events.length) {
          this.zone.run(() => {
            this.events$.next(events);
            const first = events[0];
            this.toast$.next({
              id: Date.now(),
              title: first.title || this.defaultTitle(first),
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
    if (/consult|reply|留言/.test(t)) return '/consult-messages';
    if (/questionnaire|问卷/.test(t)) return '/preop-questionnaire';
    if (/prep|准备/.test(t)) return e.operId ? `/progress/${e.operId}` : '/';
    if (/survey|随访/.test(t)) return '/survey';
    if (/progress|进度/.test(t) && e.operId) return `/progress/${e.operId}`;
    return '/messages';
  }

  private defaultTitle(e: RealtimeEvent): string {
    const t = (e.type || '').toLowerCase();
    if (/consult|reply/.test(t)) return '医护已回复您的留言';
    if (/questionnaire/.test(t)) return '术前问卷审核有更新';
    if (/prep/.test(t)) return '医护发布了新的准备事项';
    if (/schedule|change/.test(t)) return '手术安排有更新，请查看确认';
    return '您有新的消息';
  }
}
