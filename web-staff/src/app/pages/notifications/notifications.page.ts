import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { TokenService } from '../../core/token.service';

interface Note {
  id: string;
  type: string;
  title: string;
  body: string;
  level: string;
  time: string;
}

@Component({
  selector: 'app-notifications',
  imports: [DatePipe, RouterLink, RouterLinkActive],
  templateUrl: './notifications.page.html',
  styleUrl: './notifications.page.scss',
})
export class NotificationsPage implements OnInit {
  private http = inject(HttpClient);
  private tokens = inject(TokenService);

  list: Note[] = [];
  loading = true;
  error = '';

  ngOnInit(): void {
    this.http
      .get<{ code: number; message: string; data: { list: Note[] } }>('/api/staff/notifications', {
        headers: { 'X-Token': this.tokens.token || '' },
      })
      .subscribe({
        next: (res) => {
          this.loading = false;
          if (res.code === 0) this.list = res.data.list || [];
          else this.error = res.message;
        },
        error: () => {
          this.loading = false;
          this.error = '加载失败';
        },
      });
  }
}
