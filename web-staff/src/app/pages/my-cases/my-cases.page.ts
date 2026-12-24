import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, ScheduleRow } from '../../core/api.service';

@Component({
  selector: 'app-my-cases',
  imports: [DatePipe, RouterLink, RouterLinkActive],
  templateUrl: './my-cases.page.html',
  styleUrl: './my-cases.page.scss',
})
export class MyCasesPage implements OnInit {
  private api = inject(ApiService);
  list: ScheduleRow[] = [];
  total = 0;
  staffName = '';
  loading = true;
  error = '';

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading = true;
    this.api.myCases().subscribe({
      next: (res) => {
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list;
          this.total = res.data.total;
          this.staffName = res.data.staffName || '';
        } else this.error = res.message;
      },
      error: () => {
        this.loading = false;
        this.error = '加载失败';
      },
    });
  }
}
