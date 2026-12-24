import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, ScheduleRow } from '../../core/api.service';

@Component({
  selector: 'app-emergency',
  imports: [DatePipe, RouterLink, RouterLinkActive],
  templateUrl: './emergency.page.html',
  styleUrl: './emergency.page.scss',
})
export class EmergencyPage implements OnInit {
  private api = inject(ApiService);
  list: ScheduleRow[] = [];
  total = 0;
  loading = true;
  error = '';

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading = true;
    this.api.emergency().subscribe({
      next: (res) => {
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list;
          this.total = res.data.total;
        } else this.error = res.message;
      },
      error: () => {
        this.loading = false;
        this.error = '加载失败';
      },
    });
  }
}
