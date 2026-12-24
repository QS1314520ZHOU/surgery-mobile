import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, PatientRow } from '../../core/api.service';

@Component({
  selector: 'app-patients',
  imports: [DatePipe, FormsModule, RouterLink, RouterLinkActive],
  templateUrl: './patients.page.html',
  styleUrl: './patients.page.scss',
})
export class PatientsPage implements OnInit {
  private api = inject(ApiService);

  q = '';
  list: PatientRow[] = [];
  loading = true;
  error = '';

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading = true;
    this.api.patients(this.q).subscribe({
      next: (res) => {
        this.loading = false;
        if (res.code === 0) this.list = res.data.list;
        else this.error = res.message;
      },
      error: () => {
        this.loading = false;
        this.error = '加载失败';
      },
    });
  }

  tagClass(p: PatientRow): string {
    if (p.phaseLabel === '已完成') return 'done';
    if (p.urgent) return 'urgent';
    return '';
  }
}
