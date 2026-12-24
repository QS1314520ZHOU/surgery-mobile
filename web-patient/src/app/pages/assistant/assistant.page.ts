import { Component, inject } from '@angular/core';
import { ApiService } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';

@Component({
  selector: 'app-assistant',
  imports: [FormsModule, RouterLink, BottomNavComponent],
  templateUrl: './assistant.page.html',
  styleUrl: './assistant.page.scss'
})
export class AssistantPage {
  private api = inject(ApiService);
  question = '';
  busy = false;
  messages: { role: 'user' | 'assistant'; text: string; mode?: string }[] = [];
  suggestions = ['在哪里查看手术进度？', '如何查看消息？', '宣教在哪里？'];
  ask(value: string) {
    const q = value.trim();
    if (!q || this.busy || q.length > 300) return;
    this.messages.push({ role: 'user', text: q });
    this.question = '';
    this.busy = true;
this.api.appHelp(q).subscribe({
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
