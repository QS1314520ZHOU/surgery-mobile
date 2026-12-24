import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { TokenService } from '../../core/token.service';

interface Waiting {
  maskedName: string;
  phaseLabel: string;
  phase: string;
  operRoom?: string;
  operIndex?: string;
  planTime?: string;
  estimatedEndTime?: string;
  urgent?: boolean;
  srcDeptName?: string;
  scheduleFlag?: string;
  nodes: { label: string; done: boolean; time?: string }[];
  updatedAt: string;
}

@Component({
  selector: 'app-waiting',
  imports: [DatePipe, RouterLink],
  templateUrl: './waiting.page.html',
  styleUrl: './waiting.page.scss',
})
export class WaitingPage implements OnInit {
  private http = inject(HttpClient);
  private tokens = inject(TokenService);
  private route = inject(ActivatedRoute);

  data: Waiting | null = null;
  error = '';
  loading = true;
  operId = '';

  ngOnInit(): void {
    this.operId = this.route.snapshot.paramMap.get('operId') || '';
    this.load();
  }

  load(): void {
    this.loading = true;
    this.http
      .get<{ code: number; message: string; data: Waiting }>(
        `/api/patient/surgeries/waiting?operId=${this.operId}`,
        { headers: { 'X-Token': this.tokens.token || '' } }
      )
      .subscribe({
        next: (res) => {
          this.loading = false;
          if (res.code === 0) this.data = res.data;
          else this.error = res.message;
        },
        error: () => {
          this.loading = false;
          this.error = '加载失败';
        },
      });
  }
}
