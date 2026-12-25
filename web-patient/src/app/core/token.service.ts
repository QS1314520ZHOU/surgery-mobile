import { Injectable } from '@angular/core';

const KEY = 'surgery_patient_token';

@Injectable({ providedIn: 'root' })
export class TokenService {
  get token(): string | null {
    return localStorage.getItem(KEY);
  }
  set token(v: string | null) {
    if (v) localStorage.setItem(KEY, v);
    else localStorage.removeItem(KEY);
  }
  clear(): void {
    localStorage.removeItem(KEY);
    // 会话结束（解绑/登录失效）一并清掉本机准备清单勾选，
    // 避免同一设备下一位患者看到上一位的勾选状态。
    try {
      const stale: string[] = [];
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i);
        if (k?.startsWith('prep-notes:')) stale.push(k);
      }
      stale.forEach(k => localStorage.removeItem(k));
    } catch { /* 存储不可用时不阻断解绑流程 */ }
  }
}
