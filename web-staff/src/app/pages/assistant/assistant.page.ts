import { Component, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({
  selector: 'app-assistant',
  imports: [FormsModule, RouterLink, BottomNavComponent],
  templateUrl: './assistant.page.html',
  styleUrl: './assistant.page.scss'
})
export class AssistantPage {
  private http = inject(HttpClient);
  question = '';
  busy = false;
  messages: { role: 'user' | 'assistant'; text: string; mode?: string }[] = [];
  suggestions = ['如何查看今日排班？', '如何查找患者？', '在哪里查看消息？'];
  ask(value: string) {
    const q = value.trim();
    if (!q || this.busy || q.length > 300) return;
    this.messages.push({ role: 'user', text: q });
    this.question = '';
    this.busy = true;
    this.http.post<{code: number; message: string; data: {mode: string; answer: string}}>(
      '/api/app-help', { question: q, role: 'staff' }
    ).subscribe({
      next: r => {
        this.busy = false;
        this.messages.push({role: 'assistant', text: r.code === 0 ? r.data.answer : r.message, mode: r.code === 0 ? r.data.mode : 'error'});
      },
      error: () => {
        this.busy = false;
        this.messages.push({role: 'assistant', text: '服务暂不可用，请稍后重试。', mode: 'error'});
      }
    });
  }
}
