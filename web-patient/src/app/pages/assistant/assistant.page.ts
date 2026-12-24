import { Component, inject } from '@angular/core';
import { ApiService, AppHelpSource, KnowledgeItem } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';

interface ChatMessage {
  role: 'user' | 'assistant';
  text: string;
  mode?: string;
  model?: string;
  sources?: AppHelpSource[];
}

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
  messages: ChatMessage[] = [];
  suggestions = [
    '家属授权怎么开通和撤销？',
    '消息未读在哪里看？',
    '术后随访任务在哪里填？',
    '手术前禁食禁饮要注意什么？'
  ];

  // 查宣教资料
  kQuery = '';
  kBusy = false;
  kError = false;
  kSearched = false;
  kResults: KnowledgeItem[] = [];
  expandedId: string | null = null;
  private lastKQuery = '';

  ask(value: string) {
    const q = value.trim();
    if (!q || this.busy || q.length > 300) return;
    this.messages.push({ role: 'user', text: q });
    this.question = '';
    this.busy = true;
    this.api.appHelp(q).subscribe({
      next: r => {
        this.busy = false;
        if (r.code === 0) {
          this.messages.push({
            role: 'assistant',
            text: r.data.answer,
            mode: r.data.mode,
            model: r.data.model,
            sources: (r.data.sources || []).filter(s => !!s?.title)
          });
        } else {
          this.messages.push({ role: 'assistant', text: r.message, mode: 'error' });
        }
      },
      error: () => {
        this.busy = false;
        this.messages.push({ role: 'assistant', text: '服务暂不可用，请稍后重试。', mode: 'error' });
      }
    });
  }

  searchKnowledge(value?: string) {
    const q = (value ?? this.kQuery).trim();
    if (!q || this.kBusy) return;
    this.lastKQuery = q;
    this.kBusy = true;
    this.kError = false;
    this.api.knowledgeSearch(q).subscribe({
      next: r => {
        this.kBusy = false;
        this.kSearched = true;
        if (r.code === 0) {
          this.kResults = r.data.list || [];
          this.expandedId = null;
        } else {
          this.kError = true;
        }
      },
      error: () => {
        this.kBusy = false;
        this.kSearched = true;
        this.kError = true;
      }
    });
  }

  retryKnowledge() {
    if (this.lastKQuery) this.searchKnowledge(this.lastKQuery);
  }

  toggleExpand(item: KnowledgeItem) {
    this.expandedId = this.expandedId === item.id ? null : item.id;
  }

  modeLabel(mode?: string) {
    return ({ llm: 'AI生成 · 基于院内已审核资料', retrieval: '资料检索', guide: '功能指南' } as Record<string, string>)[mode || ''] || '提示';
  }

  stageLabel(s?: string) {
    return ({ preop: '术前', day: '手术当天', postop: '术后' } as Record<string, string>)[s || ''] || '';
  }

  reviewedLabel(reviewed?: boolean) {
    if (reviewed === true) return '已审核';
    if (reviewed === false) return '待院方审核';
    return '';
  }

  fmtDate(v?: string) {
    if (!v) return '';
    return v.replace('T', ' ').slice(0, 10);
  }

  sourceMeta(s: AppHelpSource) {
    const parts: string[] = [];
    if (s.version !== undefined && s.version !== null && `${s.version}` !== '') parts.push(`版本 ${s.version}`);
    const d = this.fmtDate(s.updatedAt);
    if (d) parts.push(`更新 ${d}`);
    const r = this.reviewedLabel(s.reviewed);
    if (r) parts.push(r);
    return parts.join(' · ');
  }
}
