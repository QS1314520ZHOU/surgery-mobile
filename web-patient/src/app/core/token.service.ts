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
  }
}
