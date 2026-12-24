import { Component, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService, KnowledgeItem } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-assistant',
  imports: [DatePipe, FormsModule, RouterLink, BottomNavComponent],
  templateUrl: './assistant.page.html',
  styleUrl: './assistant.page.scss'
})
export class AssistantPage {
  private http = inject(HttpClient);
  private api = inject(ApiService);
  question = '';
  busy = false;
  messages: { role: 'user' | 'assistant'; text: string; mode?: string; sources?: { title: string; version?: string; updatedAt?: string }[] }[] = [];
  suggestions = ['如何查看今日排班？', '如何查找患者？', '在哪里查看消息？'];

  // 院内知识检索：只检索审核资料条目，不生成医疗结论
  knowledgeQuery = '';
  knowledgeLoading = false;
  knowledgeError = '';
  knowledgeSearched = false;
  knowledgeResults: KnowledgeItem[] = [];
  private knowledgeSeq = 0;

  ask(value: string) {
    const q = value.trim();
    if (!q || this.busy || q.length > 300) return;
    this.messages.push({ role: 'user', text: q });
    this.question = '';
    this.busy = true;
    this.http.post<{code: number; message: string; data: {mode: string; answer: string; sources?: { title: string; version?: string; updatedAt?: string }[]}}>(
      '/api/app-help', { question: q, role: 'staff' }
    ).subscribe({
      next: r => {
        this.busy = false;
        this.messages.push({
          role: 'assistant',
          text: r.code === 0 ? r.data.answer : r.message,
          mode: r.code === 0 ? r.data.mode : 'error',
          sources: r.code === 0 ? r.data.sources : undefined,
        });
      },
      error: () => {
        this.busy = false;
        this.messages.push({role: 'assistant', text: '服务暂不可用，请稍后重试。', mode: 'error'});
      }
    });
  }

  searchKnowledge(value?: string): void {
    const q = (value ?? this.knowledgeQuery).trim();
    if (!q || this.knowledgeLoading) return;
    this.knowledgeQuery = q;
    const seq = ++this.knowledgeSeq;
    this.knowledgeLoading = true;
    this.knowledgeError = '';
    this.knowledgeSearched = true;
    this.api.knowledgeSearch(q).subscribe({
      next: (res) => {
        if (seq !== this.knowledgeSeq) return;
        this.knowledgeLoading = false;
        if (res.code === 0) this.knowledgeResults = res.data.list || [];
        else {
          this.knowledgeResults = [];
          this.knowledgeError = res.message || '检索失败，请重试';
        }
      },
      error: (err) => {
        if (seq !== this.knowledgeSeq) return;
        this.knowledgeLoading = false;
        this.knowledgeResults = [];
        this.knowledgeError = err?.error?.message || '检索失败，请检查网络后重试';
      },
    });
  }

  stageLabel(stage?: string): string {
    switch (stage) {
      case 'preop': return '术前';
      case 'day': return '手术当天';
      case 'postop': return '术后';
      default: return stage || '';
    }
  }
}
