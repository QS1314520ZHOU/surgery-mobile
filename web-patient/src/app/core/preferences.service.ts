import { Injectable } from '@angular/core';
const KEY='surgery_patient_large_text';
@Injectable({providedIn:'root'})
export class PreferencesService {
  largeText = false;
  constructor(){ this.largeText = localStorage.getItem(KEY)==='1'; this.apply(); }
  setLargeText(v:boolean){ this.largeText=v; localStorage.setItem(KEY, v?'1':'0'); this.apply(); }
  private apply(){ document.documentElement.classList.toggle('large-text', this.largeText); }
}
