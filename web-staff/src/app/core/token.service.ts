import { Injectable } from '@angular/core';
import { cacheClear } from './page-cache';

const KEY = 'surgery_staff_token';
const USER = 'surgery_staff_user';

export interface StaffUser {
  loginName: string;
  trueName: string;
  role: string;
  officeName?: string;
}

@Injectable({ providedIn: 'root' })
export class TokenService {
  get token(): string | null {
    return localStorage.getItem(KEY);
  }
  set token(v: string | null) {
    if (v) localStorage.setItem(KEY, v);
    else localStorage.removeItem(KEY);
  }
  get user(): StaffUser | null {
    const raw = localStorage.getItem(USER);
    if (!raw) return null;
    try {
      return JSON.parse(raw) as StaffUser;
    } catch {
      // 本地数据损坏时按未登录处理，不让页面构造期抛错白屏。
      localStorage.removeItem(USER);
      return null;
    }
  }
  set user(u: StaffUser | null) {
    if (u) localStorage.setItem(USER, JSON.stringify(u));
    else localStorage.removeItem(USER);
  }
  clear(): void {
    localStorage.removeItem(KEY);
    localStorage.removeItem(USER);
    cacheClear();
  }
}
