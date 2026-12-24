import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { TokenService } from '../../core/token.service';

interface Consult {
  operId: string;
  patient?: Record<string, unknown>;
  operName?: string;
  diagnosis?: string;
  mazuiMethodHis?: string;
  operLevel?: string;
  anesSummary: { label: string; value: string }[];
  labs: { label: string; value: string }[];
  note?: string;
}

@Component({
  selector: 'app-consult',
  imports: [DatePipe, RouterLink],
  templateUrl: './consult.page.html',
  styleUrl: './consult.page.scss',
})
export class ConsultPage implements OnInit {
  private http = inject(HttpClient);
  private tokens = inject(TokenService);
  private route = inject(ActivatedRoute);

  data: Consult | null = null;
  error = '';
  loading = true;
  operId = '';

  ngOnInit(): void {
    this.operId = this.route.snapshot.paramMap.get('operId') || '';
    this.http
      .get<{ code: number; message: string; data: Consult }>(
        `/api/patient/surgeries/consult?operId=${this.operId}`,
        { headers: { 'X-Token': this.tokens.token || '' } }
      )
      .subscribe({
        next: (res) => {
          this.loading = false;
          if (res.code === 0) this.data = res.data;
          else this.error = res.message;
        },
        error: (err) => {
          this.loading = false;
          this.error = err?.error?.message || '加载失败';
        },
      });
  }
}
