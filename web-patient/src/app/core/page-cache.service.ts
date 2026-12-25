import { Injectable } from '@angular/core';

/**
 * 页面数据内存缓存：从详情/子页返回时先用旧数据渲染（不整页闪 loading），
 * 再在后台刷新。仅内存保存、不落盘；解绑/重新绑定/登录失效时必须 clear()，
 * 避免上一位患者的数据闪现。
 */
@Injectable({ providedIn: 'root' })
export class PageCacheService {
  private store = new Map<string, unknown>();

  get<T>(key: string): T | null {
    return (this.store.get(key) as T) ?? null;
  }

  set(key: string, value: unknown): void {
    this.store.set(key, value);
  }

  clear(): void {
    this.store.clear();
  }
}
