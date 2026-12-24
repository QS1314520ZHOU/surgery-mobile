import { Injectable } from '@angular/core';

/**
 * 平台适配层（第四阶段：微信小程序适配准备）。
 *
 * 现状：患者端是移动网页，未来可嵌入微信小程序 web-view（或迁移为原生小程序）。
 * 所有平台差异收口到本服务，页面只调用 shareLink / requestSubscribeMessage /
 * storage / onShow / onHide，不直接摸 window.wx，避免散落的环境判断。
 *
 * 约定（与小程序宿主对接时需宿主配合）：
 * - 分享：web-view 内调用 wx.miniProgram.postMessage({data:{type:'share',title,url}})，
 *   宿主页面在 onShareAppMessage 中读取并转发；postMessage 仅在分享/后退等时机送达，
 *   因此同时保留页面上可见的链接文本兜底。
 * - 订阅消息：wx.requestSubscribeMessage 是小程序原生 API，web-view 内通常不可用，
 *   需宿主原生页代为调起；本服务在不可用时如实返回 unsupported，不假装已订阅。
 * - 生命周期：宿主可通过 postMessage 向 web-view 发送 {type:'app:onShow'|'app:onHide'}，
 *   网页侧同时监听 visibilitychange / pagehide。
 * - 存储：当前映射 localStorage；原生小程序迁移时映射 wx.getStorageSync /
 *   wx.setStorageSync / wx.removeStorageSync（同步语义一致）。
 */

export type ShareMethod = 'miniProgram' | 'webShare' | 'clipboard' | 'unsupported';
export interface ShareResult { method: ShareMethod; ok: boolean; }
export interface ShareLinkOptions { title: string; url: string; text?: string; }

export type SubscribeStatus = 'accepted' | 'rejected' | 'unsupported' | 'failed';
export interface SubscribeResult {
  status: SubscribeStatus;
  /** 每个模板的授权结果（accept/reject/ban 等），小程序环境才有。 */
  detail?: Record<string, string>;
}

interface WxMiniProgramBridge {
  postMessage?: (options: { data: unknown }) => void;
  getEnv?: (callback: (res: { miniprogram: boolean }) => void) => void;
}
interface WxGlobal {
  miniProgram?: WxMiniProgramBridge;
  requestSubscribeMessage?: (options: {
    tmplIds: string[];
    success?: (res: Record<string, string>) => void;
    fail?: (err: unknown) => void;
  }) => void;
}
interface WxWindow extends Window {
  wx?: WxGlobal;
  __wxjs_environment?: string;
}

@Injectable({ providedIn: 'root' })
export class PlatformService {
  private get wxWindow(): WxWindow | null {
    return typeof window === 'undefined' ? null : (window as WxWindow);
  }
  private get wx(): WxGlobal | undefined {
    return this.wxWindow?.wx;
  }
  private get userAgent(): string {
    return typeof navigator === 'undefined' ? '' : navigator.userAgent || '';
  }

  /** 是否运行在微信小程序 web-view 内。无 wx 环境时安全返回 false。 */
  isWechatMiniProgram(): boolean {
    const w = this.wxWindow;
    if (!w) return false;
    if (w.__wxjs_environment === 'miniprogram') return true;
    if (/miniProgram/i.test(this.userAgent)) return true;
    return !!this.wx?.miniProgram;
  }

  /** 是否在微信内置浏览器（公众号/扫码打开，非小程序）。 */
  isWechatBrowser(): boolean {
    return /MicroMessenger/i.test(this.userAgent) && !this.isWechatMiniProgram();
  }

  /**
   * 分享链接：小程序内通知宿主分享；网页优先系统分享面板，兜底复制到剪贴板。
   * 返回实际走通的方式，供页面区分提示文案。用户取消系统分享时 ok=false，
   * 不再强行复制，避免打扰。
   */
  async shareLink(options: ShareLinkOptions): Promise<ShareResult> {
    const { title, url, text } = options;
    if (this.isWechatMiniProgram() && this.wx?.miniProgram?.postMessage) {
      try {
        this.wx.miniProgram.postMessage({ data: { type: 'share', title, url, text } });
        return { method: 'miniProgram', ok: true };
      } catch { /* 桥接失败则继续走网页兜底 */ }
    }
    if (typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
      try {
        await navigator.share({ title, text: text || title, url });
        return { method: 'webShare', ok: true };
      } catch (err) {
        if ((err as { name?: string })?.name === 'AbortError') {
          return { method: 'webShare', ok: false };
        }
        /* 系统分享不可用时落到剪贴板兜底 */
      }
    }
    if (await this.copyToClipboard(url)) return { method: 'clipboard', ok: true };
    return { method: 'unsupported', ok: false };
  }

  private async copyToClipboard(text: string): Promise<boolean> {
    try {
      if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(text);
        return true;
      }
    } catch { /* 继续尝试旧式复制 */ }
    try {
      const textarea = document.createElement('textarea');
      textarea.value = text;
      textarea.setAttribute('readonly', '');
      textarea.style.position = 'fixed';
      textarea.style.opacity = '0';
      document.body.appendChild(textarea);
      textarea.select();
      const ok = document.execCommand('copy');
      textarea.remove();
      return ok;
    } catch {
      return false;
    }
  }

  /**
   * 请求小程序订阅消息授权。仅小程序环境且 wx.requestSubscribeMessage 可用时
   * 真正调起；网页/微信浏览器返回 unsupported（订阅消息是小程序能力）。
   * 永不 reject，调用方按 status 提示。
   */
  requestSubscribeMessage(templateIds: string[]): Promise<SubscribeResult> {
    const ids = (templateIds || []).filter(Boolean);
    if (!ids.length || !this.isWechatMiniProgram() || !this.wx?.requestSubscribeMessage) {
      return Promise.resolve({ status: 'unsupported' });
    }
    return new Promise<SubscribeResult>(resolve => {
      try {
        this.wx!.requestSubscribeMessage!({
          tmplIds: ids,
          success: res => {
            const detail: Record<string, string> = {};
            for (const id of ids) if (res?.[id]) detail[id] = res[id];
            const accepted = ids.some(id => detail[id] === 'accept');
            resolve({ status: accepted ? 'accepted' : 'rejected', detail });
          },
          fail: () => resolve({ status: 'failed' }),
        });
      } catch {
        resolve({ status: 'failed' });
      }
    });
  }

  /**
   * 键值存储抽象。当前为 localStorage（隐私模式/配额异常时静默失败）；
   * 原生小程序迁移时映射 wx.getStorageSync/setStorageSync/removeStorageSync。
   */
  readonly storage = {
    get: (key: string): string | null => {
      try { return localStorage.getItem(key); } catch { return null; }
    },
    set: (key: string, value: string): void => {
      try { localStorage.setItem(key, value); } catch { /* 存储不可用时不阻断业务 */ }
    },
    remove: (key: string): void => {
      try { localStorage.removeItem(key); } catch { /* 同上 */ }
    },
  };

  /** 页面回到前台（visibilitychange / pageshow / 宿主 app:onShow）。返回取消订阅函数。 */
  onShow(callback: () => void): () => void {
    return this.onLifecycle('show', callback);
  }

  /** 页面进入后台（visibilitychange / pagehide / 宿主 app:onHide）。返回取消订阅函数。 */
  onHide(callback: () => void): () => void {
    return this.onLifecycle('hide', callback);
  }

  private onLifecycle(kind: 'show' | 'hide', callback: () => void): () => void {
    if (typeof document === 'undefined' || typeof window === 'undefined') return () => undefined;
    const onVisibility = () => {
      if ((kind === 'show') === (document.visibilityState === 'visible')) callback();
    };
    const onPageEvent = () => callback();
    const onMessage = (event: MessageEvent) => {
      const data = event?.data as { type?: string } | undefined;
      if (data?.type === (kind === 'show' ? 'app:onShow' : 'app:onHide')) callback();
    };
    const pageEvent = kind === 'show' ? 'pageshow' : 'pagehide';
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener(pageEvent, onPageEvent);
    window.addEventListener('message', onMessage);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener(pageEvent, onPageEvent);
      window.removeEventListener('message', onMessage);
    };
  }
}
