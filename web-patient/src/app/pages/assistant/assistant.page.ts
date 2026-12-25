import { Component, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { ApiService, AppHelpSource, KnowledgeItem } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { FmtDatePipe, FmtTextPipe, VersionLabelPipe, formatDateValue, formatVersion } from '../../core/format.pipe';
import { PageCacheService } from '../../core/page-cache.service';

interface ChatMessage {
  role: 'user' | 'assistant';
  text: string;
  mode?: string;
  model?: string;
  sources?: AppHelpSource[];
}

@Component({
  selector: 'app-assistant',
  imports: [IconComponent, FormsModule, RouterLink, BottomNavComponent, FmtDatePipe, FmtTextPipe, VersionLabelPipe],
  templateUrl: './assistant.page.html',
  styleUrl: './assistant.page.scss'
})
export class AssistantPage implements OnInit {
  private api = inject(ApiService);
  private pageCache = inject(PageCacheService);
  question = '';
  busy = false;
  messages: ChatMessage[] = [];
  lengthError = '';
  private askSeq = 0;

  // 查宣教资料
  kQuery = '';
  kBusy = false;
  kError = false;
  kSearched = false;
  kResults: KnowledgeItem[] = [];
  expandedId: string | null = null;
  kLengthError = '';
  private lastKQuery = '';
  private kSeq = 0;

  ngOnInit() {
    // 返回本页保留旧对话与检索结果，不闪空态。
    const cached = this.pageCache.get<{messages:ChatMessage[];kResults:KnowledgeItem[];kSearched:boolean;kQuery:string}>('assistant');
    if (cached) {
      this.messages = cached.messages || [];
      this.kResults = cached.kResults || [];
      this.kSearched = !!cached.kSearched;
      this.kQuery = cached.kQuery || '';
    }
  }

  private saveCache() {
    this.pageCache.set('assistant', {
      messages: this.messages, kResults: this.kResults,
      kSearched: this.kSearched, kQuery: this.kQuery,
    });
  }

  ask(value: string) {
    const q = value.trim();
    this.lengthError = '';
    if (q.length > 300) { this.lengthError = '功能问题不能超过 300 字'; return; }
    if (!q || this.busy) return;
    const seq = ++this.askSeq;
    this.messages.push({ role: 'user', text: q });
    this.question = '';
    this.busy = true;
    this.api.appHelp(q).subscribe({
      next: r => {
        if (seq !== this.askSeq) return;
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
        this.saveCache();
      },
      error: () => {
        if (seq !== this.askSeq) return;
        this.busy = false;
        this.messages.push({ role: 'assistant', text: '服务暂不可用，请稍后重试。', mode: 'error' });
        this.saveCache();
      }
    });
  }

  searchKnowledge(value?: string) {
    const q = (value ?? this.kQuery).trim();
    this.kLengthError = '';
    if (q.length > 60) { this.kLengthError = '关键词不能超过 60 字'; return; }
    if (!q || this.kBusy) return;
    const seq = ++this.kSeq;
    this.lastKQuery = q;
    this.kBusy = true;
    this.kError = false;
    this.api.knowledgeSearch(q).subscribe({
      next: r => {
        if (seq !== this.kSeq) return;
        this.kBusy = false;
        this.kSearched = true;
        if (r.code === 0) {
          this.kResults = r.data.list || [];
          this.expandedId = null;
        } else {
          this.kError = true;
        }
        this.saveCache();
      },
      error: () => {
        if (seq !== this.kSeq) return;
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

  reviewedLabel(reviewed?: boolean, reviewStatus?: string) {
    // app-help 来源只带 reviewStatus，知识检索带 reviewed，两者都认。
    if (reviewed === true || reviewStatus === 'approved') return '已审核';
    if (reviewed === false || reviewStatus === 'pending' || reviewStatus === 'returned') return '待院方审核';
    return '';
  }

  sourceMeta(s: AppHelpSource) {
    const parts: string[] = [];
    if (s.version !== undefined && s.version !== null && `${s.version}` !== '') parts.push(formatVersion(s.version));
    if (s.updatedAt) parts.push(`更新 ${formatDateValue(s.updatedAt, 'list')}`);
    const r = this.reviewedLabel(s.reviewed, s.reviewStatus);
    if (r) parts.push(r);
    return parts.join(' · ');
  }
}
