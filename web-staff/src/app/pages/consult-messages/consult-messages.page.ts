import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { Subscription } from 'rxjs';
import { RealtimeService } from '../../core/realtime.service';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiService, ConsultMessage } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { TokenService } from '../../core/token.service';
import { ListDatePipe, formatEmbeddedDates, lengthError } from '../../core/format';
import { aiModeLabel } from '../../core/ai-draft';
import { cacheGet, cacheSet } from '../../core/page-cache';

type ConsultFilter = 'pending' | 'all' | 'transferred' | 'resolved';

/** 医护咨询留言：患者留言脱敏展示，医护回复留痕；不替代正式医患沟通渠道。 */
@Component({
  selector: 'app-consult-messages',
  imports: [ListDatePipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './consult-messages.page.html',
  styleUrl: './consult-messages.page.scss',
})
export class ConsultMessagesPage implements OnInit, OnDestroy {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private tokens = inject(TokenService);
  private realtime = inject(RealtimeService);
  private subs = new Subscription();
  hasNewEvents = false;

  readonly filters: { value: ConsultFilter; label: string }[] = [
    { value: 'pending', label: '待回复' },
    { value: 'all', label: '全部' },
    { value: 'transferred', label: '已转人工' },
    { value: 'resolved', label: '转人工已办结' },
  ];

  filter: ConsultFilter = 'pending';
  list: ConsultMessage[] = [];
  pendingCount: number | null = null;
  transferredCount: number | null = null;
  transferNotes: Record<string, string> = {};
  loading = true;
  error = '';
  drafts: Record<string, string> = {};
  submittingId = '';
  actionError = '';
  actionDone = '';
  replyInvalidId = '';
  transferInvalidId = '';
  /** AI 回复草稿：正在生成的留言 id 与逐条元信息（mode/note/摘要/错误）。 */
  aiBusyId = '';
  aiMeta: Record<string, { mode: string; model: string; note: string; questionSummary: string; error: string; filledDraft: string }> = {};
  private seq = 0;

  get myName(): string {
    return this.tokens.user?.trueName || '';
  }

  ngOnInit(): void {
    const s = this.route.snapshot.queryParamMap.get('status');
    if (s === 'pending' || s === 'all' || s === 'transferred' || s === 'resolved') this.filter = s;
    const cached = cacheGet<{ list: ConsultMessage[]; pendingCount: number | null; transferredCount: number | null }>(`consult:${this.filter}`);
    if (cached) { this.list = cached.list; this.pendingCount = cached.pendingCount; this.transferredCount = cached.transferredCount; }
    this.load();
    this.subs.add(this.realtime.events$.subscribe((events) => {
      if (!events.some((e) => /consult|留言/i.test(e.type || ''))) return;
      if (this.submittingId) this.hasNewEvents = true;
      else this.load(true);
    }));
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
  }

  refreshFromBanner(): void {
    this.hasNewEvents = false;
    this.load(true);
  }

  load(silent = false): void {
    const seq = ++this.seq;
    const cached = cacheGet<{ list: ConsultMessage[]; pendingCount: number | null; transferredCount: number | null }>(`consult:${this.filter}`);
    if (cached) { this.list = cached.list; this.pendingCount = cached.pendingCount; this.transferredCount = cached.transferredCount; }
    if (!silent) this.loading = true;
    this.error = '';
    this.api.consultMessages(this.filter).subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list || [];
          this.transferredCount = res.data.transferredCount ?? this.transferredCount;
          this.pendingCount =
            res.data.pendingCount ??
            (this.filter === 'pending'
              ? this.list.filter((m) => !this.isReplied(m)).length
              : this.pendingCount);
          cacheSet(`consult:${this.filter}`, { list: this.list, pendingCount: this.pendingCount, transferredCount: this.transferredCount });
        } else {
          this.error = res.message || '加载失败';
        }
      },
      error: (err) => {
        if (seq !== this.seq) return;
        this.loading = false;
        this.error = err?.error?.message || '加载失败，请检查网络后重试';
      },
    });
  }

  setFilter(value: ConsultFilter): void {
    if (this.filter === value) return;
    this.filter = value;
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { status: value === 'pending' ? null : value },
      queryParamsHandling: 'merge',
      replaceUrl: true,
    });
    this.load();
  }

  isReplied(m: ConsultMessage): boolean {
    const s = (m.status || '').toLowerCase();
    return !!m.reply || ['replied', 'done', 'closed', '已回复'].includes(s);
  }

  statusLabel(m: ConsultMessage): string {
    return this.isReplied(m) ? '已回复' : '待回复';
  }

  transferLabel(m: ConsultMessage): string {
    return m.transferStatus === 'transferred' ? '已转人工'
      : m.transferStatus === 'resolved' ? '转人工已办结' : '';
  }

  transferAct(m: ConsultMessage, action: 'transfer' | 'resolve'): void {
    if (this.submittingId || this.aiBusyId) return;
    const over = lengthError(this.transferNotes[m.id], 500, '转人工说明');
    if (over) { this.transferInvalidId = m.id; this.actionError = over; return; }
    const note = (this.transferNotes[m.id] || '').trim() || undefined;
    this.submittingId = m.id;
    this.actionError = '';
    this.actionDone = '';
    const req = action === 'transfer'
      ? this.api.transferConsultMessage(m.id, note)
      : this.api.resolveConsultMessage(m.id, note);
    req.subscribe({
      next: (res) => {
        this.submittingId = '';
        if (res.code === 0) {
          Object.assign(m, res.data || {});
          m.transferStatus = res.data?.transferStatus ||
            (action === 'transfer' ? 'transferred' : 'resolved');
          this.transferNotes[m.id] = '';
          this.actionDone = action === 'transfer' ? '已转人工处理。' : '转人工已办结。';
          this.load(true);
        } else {
          this.actionError = res.message || '操作失败，请重试（输入已保留）';
        }
      },
      error: (err) => {
        this.submittingId = '';
        this.actionError = err?.error?.message || '操作失败，请检查网络后重试（输入已保留）';
      },
    });
  }

  /** 脱敏：优先后端脱敏名，否则本地只保留首字。 */
  maskedName(m: ConsultMessage): string {
    if (m.patientNameMasked) return m.patientNameMasked;
    const name = (m.patientName || '').trim();
    if (!name) return '患者';
    return name.length <= 1 ? `${name}*` : `${name[0]}${'*'.repeat(Math.min(name.length - 1, 2))}`;
  }

  contentOf(m: ConsultMessage): string {
    return m.content || m.message || m.question || '（无留言内容）';
  }

  aiModeText(m: ConsultMessage): string {
    const meta = this.aiMeta[m.id];
    if (!meta) return '';
    return aiModeLabel(meta.mode) + (meta.mode === 'llm' && meta.model ? ` · ${meta.model}` : '');
  }

  /** AI 回复草稿：填入回复框可编辑，人工确认后手动发送，不自动发送。 */
  genAiReply(m: ConsultMessage): void {
    if (this.aiBusyId || this.submittingId) return;
    this.aiBusyId = m.id;
    const prev = this.aiMeta[m.id];
    if (prev) prev.error = '';
    this.api.aiConsultReplyDraft(m.id).subscribe({
      next: (res) => {
        this.aiBusyId = '';
        if (res.code !== 0) {
          this.aiMeta[m.id] = {
            mode: prev?.mode || '', model: prev?.model || '',
            note: prev?.note || '', questionSummary: prev?.questionSummary || '',
            filledDraft: prev?.filledDraft || '',
            error: res.message || '回复草稿生成失败，回复框已有内容已保留，请重试',
          };
          return;
        }
        const r = res.data || {};
        const draft = (r.draftText || '').trim();
        this.aiMeta[m.id] = {
          mode: r.mode || 'draft', model: r.model || '',
          note: formatEmbeddedDates(r.note || ''),
          questionSummary: formatEmbeddedDates(r.questionSummary || ''),
          filledDraft: prev?.filledDraft || '',
          error: draft ? '' : '未生成回复草稿，请人工填写回复。',
        };
        if (draft) {
          // 已有手写内容不覆盖：追加草稿供取舍；上一版 AI 草稿则替换，避免新旧两版叠加
          const cur = (this.drafts[m.id] || '').trim();
          const prevFilled = (prev?.filledDraft || '').trim();
          let appended = false;
          if (!cur || cur === prevFilled || cur === draft) {
            this.drafts[m.id] = draft;
          } else if (prevFilled && cur.includes(prevFilled)) {
            this.drafts[m.id] = cur.replace(prevFilled, draft);
          } else if (!cur.includes(draft)) {
            this.drafts[m.id] = `${cur}\n${draft}`;
            appended = true;
          }
          this.aiMeta[m.id].filledDraft = draft;
          this.replyInvalidId = '';
          const over = this.drafts[m.id].length > 1000;
          this.actionDone = over
            ? '草稿已填入回复框，超过 1000 字请删减后发送（未自动发送）。'
            : appended
              ? '草稿已追加到回复框已有内容之后，未发送，请人工取舍编辑后手动发送。'
              : '草稿已填入回复框，未发送，请人工核对编辑后手动发送。';
          this.actionError = '';
        }
      },
      error: (err) => {
        this.aiBusyId = '';
        this.aiMeta[m.id] = {
          mode: prev?.mode || '', model: prev?.model || '',
          note: prev?.note || '', questionSummary: prev?.questionSummary || '',
          filledDraft: prev?.filledDraft || '',
          error: err?.error?.message || '回复草稿生成失败，回复框已有内容已保留，请检查网络后重试',
        };
      },
    });
  }

  reply(m: ConsultMessage): void {
    if (this.submittingId || this.aiBusyId) return;
    const over = lengthError(this.drafts[m.id], 1000, '回复留言');
    if (over) { this.replyInvalidId = m.id; this.actionError = over; return; }
    const reply = (this.drafts[m.id] || '').trim();
    if (!reply) {
      this.replyInvalidId = m.id;
      this.actionError = '请先填写回复内容。';
      return;
    }
    this.submittingId = m.id;
    this.actionError = '';
    this.actionDone = '';
    this.api.replyConsultMessage(m.id, reply).subscribe({
      next: (res) => {
        this.submittingId = '';
        if (res.code === 0) {
          const wasPending = !this.isReplied(m);
          m.reply = res.data?.reply || reply;
          m.repliedBy = res.data?.repliedBy || this.myName || m.repliedBy;
          m.repliedAt = res.data?.repliedAt || new Date().toISOString();
          m.status = res.data?.status || 'replied';
          this.drafts[m.id] = '';
          if (wasPending && this.pendingCount !== null && this.pendingCount > 0) {
            this.pendingCount -= 1;
          }
          this.actionDone = '回复已发送并留痕。';
          if (this.filter === 'pending') {
            this.list = this.list.filter((x) => x.id !== m.id);
          }
        } else {
          this.actionError = res.message || '回复失败，请重试（输入已保留）';
        }
      },
      error: (err) => {
        this.submittingId = '';
        this.actionError =
          err?.error?.message || '回复失败，请检查网络后重试（输入已保留）';
      },
    });
  }
}
