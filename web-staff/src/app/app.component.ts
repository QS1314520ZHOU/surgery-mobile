import { Component, OnDestroy, inject, signal } from '@angular/core';
import { Router, RouterOutlet } from '@angular/router';
import { Subscription } from 'rxjs';
import { RealtimeService, RealtimeToast } from './core/realtime.service';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet],
  templateUrl: './app.component.html',
  styleUrl: './app.component.scss'
})
export class AppComponent implements OnDestroy {
  private realtime = inject(RealtimeService);
  private router = inject(Router);
  readonly toast = signal<RealtimeToast | null>(null);
  private subs = new Subscription();

  constructor() {
    this.realtime.start();
    this.subs.add(this.realtime.toast$.subscribe(t => this.toast.set(t)));
  }

  openToast(): void {
    const t = this.toast();
    this.realtime.dismissToast();
    if (t) void this.router.navigateByUrl(t.route);
  }

  dismissToast(event: Event): void {
    event.stopPropagation();
    this.realtime.dismissToast();
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
  }
}
