import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { TokenService } from '../../core/token.service';
import { ApiService, SurgerySummary } from '../../core/api.service';

interface SurveyHistory {
  id: string;
  painScore?: number;
  comment?: string;
  submittedAt?: string;
}

@Component({
  selector: 'app-survey',
  imports: [DatePipe, FormsModule, RouterLink, RouterLinkActive],
  templateUrl: './survey.page.html',
  styleUrl: './survey.page.scss',
})
export class SurveyPage implements OnInit {
  private http = inject(HttpClient);
  private tokens = inject(TokenService);
  private api = inject(ApiService);

  surgeries: SurgerySummary[] = [];
  operId = '';
  painScore = 2;
  nausea = '无';
  mobility = '可自主活动';
  sleep = '尚可';
  comment = '';
  submitted = false;
  error = '';
  history: SurveyHistory[] = [];

  ngOnInit(): void {
    this.api.surgeries().subscribe({
      next: (res) => {
        if (res.code === 0) {
          this.surgeries = res.data;
          if (this.surgeries.length) this.operId = this.surgeries[0].operId;
        }
      },
    });
    this.loadHistory();
  }

  loadHistory(): void {
    this.http
      .get<{ code: number; data: { list: SurveyHistory[] } }>('/api/patient/surveys', {
        headers: { 'X-Token': this.tokens.token || '' },
      })
      .subscribe({
        next: (res) => {
          if (res.code === 0) this.history = res.data.list || [];
        },
      });
  }

  submit(): void {
    this.error = '';
    this.submitted = false;
    this.http
      .post<{ code: number; message: string; data: { ok: boolean; thanks: string } }>(
        '/api/patient/surveys',
        {
          operId: this.operId,
          painScore: this.painScore,
          nausea: this.nausea,
          mobility: this.mobility,
          sleep: this.sleep,
          comment: this.comment,
        },
        { headers: { 'X-Token': this.tokens.token || '' } }
      )
      .subscribe({
        next: (res) => {
          if (res.code === 0) {
            this.submitted = true;
            this.comment = '';
            this.loadHistory();
          } else {
            this.error = res.message;
          }
        },
        error: (err) => (this.error = err?.error?.message || '提交失败'),
      });
  }
}
