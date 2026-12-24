import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ApiService, Progress, Prep } from '../../core/api.service';

@Component({
  selector: 'app-progress',
  imports: [DatePipe, RouterLink],
  templateUrl: './progress.page.html',
  styleUrl: './progress.page.scss',
})
export class ProgressPage implements OnInit {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);

  data: Progress | null = null;
  prep: Prep | null = null;
  error = '';
  loading = true;

  ngOnInit(): void {
    const operId = this.route.snapshot.paramMap.get('operId') || '';
    this.api.progress(operId).subscribe({
      next: (res) => {
        this.loading = false;
        if (res.code === 0) {
          this.data = res.data;
          this.api.prep(operId).subscribe({
            next: (p) => {
              if (p.code === 0) this.prep = p.data;
            },
          });
        } else {
          this.error = res.message;
        }
      },
      error: (err) => {
        this.loading = false;
        this.error = err?.error?.message || '加载失败';
      },
    });
  }
}
