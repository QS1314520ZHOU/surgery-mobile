import { Injectable } from '@angular/core';
import { BehaviorSubject } from 'rxjs';
const KEY='surgery_patient_unread_count';
@Injectable({providedIn:'root'})
export class UnreadService {
  readonly count$ = new BehaviorSubject<number>(Number(localStorage.getItem(KEY)||0)||0);
  get count(){ return this.count$.value; }
  set(n:number){ const v=Math.max(0, Math.floor(n||0)); localStorage.setItem(KEY,String(v)); this.count$.next(v); }
  decrement(){ this.set(this.count-1); }
  clear(){ this.set(0); }
}
