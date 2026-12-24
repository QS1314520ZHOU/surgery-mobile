import { Component, OnDestroy, inject, signal } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { Subscription } from 'rxjs';
import { PreferencesService } from './core/preferences.service';
import { NetworkService } from './core/network.service';

@Component({selector:'app-root',imports:[RouterOutlet],templateUrl:'./app.component.html',styleUrl:'./app.component.scss'})
export class AppComponent implements OnDestroy {
  // 注入即在启动时恢复大字号偏好（localStorage -> html.large-text），路由刷新后不丢失。
  private prefs = inject(PreferencesService);
  private network = inject(NetworkService);
  readonly online = signal(this.network.online);
  readonly recovered = signal(false);
  private subs = new Subscription();
  private recoveredTimer?: ReturnType<typeof setTimeout>;

  constructor() {
    this.subs.add(this.network.online$.subscribe(v => {
      this.online.set(v);
      if (!v) this.recovered.set(false);
    }));
    this.subs.add(this.network.recovered$.subscribe(() => {
      this.recovered.set(true);
      clearTimeout(this.recoveredTimer);
      this.recoveredTimer = setTimeout(() => this.recovered.set(false), 4000);
    }));
  }

  ngOnDestroy() {
    this.subs.unsubscribe();
    clearTimeout(this.recoveredTimer);
  }
}
