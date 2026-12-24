import { Injectable } from '@angular/core';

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
    return raw ? (JSON.parse(raw) as StaffUser) : null;
  }
  set user(u: StaffUser | null) {
    if (u) localStorage.setItem(USER, JSON.stringify(u));
    else localStorage.removeItem(USER);
  }
  clear(): void {
    localStorage.removeItem(KEY);
    localStorage.removeItem(USER);
  }
}
