import { Component, OnInit, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import {
  ApiService,
  Handover,
  HandoverBox,
  HandoverItem,
} from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { TokenService } from '../../core/token.service';
import { ListDatePipe, formatDay, formatEmbeddedDates, lengthError } from '../../core/format';
import { aiCountsRows, aiModeLabel, copyAiText } from '../../core/ai-draft';
import { cacheGet, cacheSet } from '../../core/page-cache';

interface DraftItem {
  title: string;
  detail: string;
  priority: 'normal' | 'high';
  operId: string;
}

const emptyItem = (): DraftItem => ({
  title: '',
  detail: '',
  priority: 'normal',
  operId: '',
});

/**
 * 交接班（S11）：收到的待确认、我发出的、全部历史；
 * 新建交接（事项可关联手术）与接收确认，确认人/时间留痕。
 */
@Component({
  selector: 'app-handover',
  imports: [ListDatePipe, FormsModule, RouterLink, BottomNavComponent, IconComponent],
  templateUrl: './handover.page.html',
})
export class HandoverPage implements OnInit {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private tokens = inject(TokenService);

  readonly boxes: { value: HandoverBox; label: string }[] = [
    { value: 'in', label: '收到的' },
    { value: 'out', label: '我发出的' },
    { value: 'all', label: '全部' },
  ];

  box: HandoverBox = 'in';
  list: Handover[] = [];
  pendingInCount: number | null = null;
  loading = true;
  error = '';

  /** 正在二次确认的交接 id（先点“确认接收”，再点“确认”才提交）。 */
  confirmingId = '';
  /** 正在提交确认的交接 id，防重复。 */
  submittingId = '';
  /** 正在逐项确认的事项键 `${handoverId}:${index}`。 */
  confirmingItemKey = '';
  actionError = '';
  actionDone = '';

  showForm = false;
  form = {
    toStaff: '',
    toStaffId: '',
    shiftDate: this.today(),
    note: '',
    items: [emptyItem()] as DraftItem[],
  };
  formError = '';
  invalidField = '';
  creating = false;

  // AI 交接草稿：填入创建表单备注，可编辑，不自动发出
  aiDraft: {
    mode: string; model: string; note: string;
    counts: { label: string; value: string }[]; draft: string;
  } | null = null;
  aiBusy = false;
  aiError = '';
  aiFeedback = '';
  /** 上一版已填入整单备注的草稿段，重新填入时替换而非叠加两版。 */
  private aiFilledDraft = '';

  private seq = 0;

  /** 必填项（接收人 + 每条事项标题）齐全才可发出，与其它表单禁用口径一致。 */
  get createReady(): boolean {
    return !!this.form.toStaff.trim() && this.form.items.every((i) => !!i.title.trim());
  }

  get myName(): string {
    return this.tokens.user?.trueName || '';
  }

  ngOnInit(): void {
    const box = this.route.snapshot.queryParamMap.get('box');
    if (box === 'in' || box === 'out' || box === 'all') {
      this.box = box;
    }
    const cached = cacheGet<{ list: Handover[]; pendingInCount: number | null }>(`handover:${this.box}`);
    if (cached) { this.list = cached.list; this.pendingInCount = cached.pendingInCount; }
    this.load();
  }

  private today(): string {
    const d = new Date();
    const pad = (n: number) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  }

  load(): void {
    const seq = ++this.seq;
    const cached = cacheGet<{ list: Handover[]; pendingInCount: number | null }>(`handover:${this.box}`);
    if (cached) { this.list = cached.list; this.pendingInCount = cached.pendingInCount; }
    this.loading = true;
    this.error = '';
    this.api.handovers(this.box).subscribe({
      next: (res) => {
        if (seq !== this.seq) return;
        this.loading = false;
        if (res.code === 0) {
          this.list = res.data.list || [];
          this.pendingInCount =
            res.data.pendingInCount ??
            (this.box === 'in'
              ? this.list.filter((h) => !this.isConfirmed(h)).length
              : this.pendingInCount);
          cacheSet(`handover:${this.box}`, { list: this.list, pendingInCount: this.pendingInCount });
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

  setBox(value: HandoverBox): void {
    if (this.box === value) return;
    this.box = value;
    this.confirmingId = '';
    this.actionError = '';
    this.actionDone = '';
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { box: value === 'in' ? null : value },
      queryParamsHandling: 'merge',
      replaceUrl: true,
    });
    this.load();
  }

  isConfirmed(h: Handover): boolean {
    const s = (h.status || 'pending').toLowerCase();
    return ['confirmed', 'done', 'completed', '已确认', '已接收'].includes(s);
  }

  statusLabel(h: Handover): string {
    return this.isConfirmed(h) ? '已确认' : '待确认';
  }

  /** 只有接收人本人可确认；“收到的”页签默认即本人收到的。 */
  canConfirm(h: Handover): boolean {
    if (this.isConfirmed(h)) return false;
    if (this.box === 'in') return true;
    return !!this.myName && h.toStaff === this.myName;
  }

  isHigh(item: HandoverItem): boolean {
    return (item.priority || '').toLowerCase() === 'high';
  }

  shiftLabel(h: Handover): string {
    return formatDay(h.shiftDate, '未注明日期');
  }

  askConfirm(h: Handover): void {
    this.confirmingId = h.id;
    this.actionError = '';
    this.actionDone = '';
  }

  cancelConfirm(): void {
    this.confirmingId = '';
  }

  confirm(h: Handover): void {
    if (this.submittingId || !this.canConfirm(h)) return;
    this.submittingId = h.id;
    this.actionError = '';
    this.actionDone = '';
    this.api.confirmHandover(h.id).subscribe({
      next: (res) => {
        this.submittingId = '';
        if (res.code === 0) {
          h.status = res.data?.status || 'confirmed';
          h.confirmedBy = this.myName || h.confirmedBy;
          h.confirmedAt = res.data?.confirmedAt || new Date().toISOString();
          this.confirmingId = '';
          if (this.pendingInCount !== null && this.pendingInCount > 0) {
            this.pendingInCount -= 1;
          }
          this.actionDone = '已确认接收，确认记录已留痕。';
        } else {
          this.actionError = res.message || '确认失败，请重试';
        }
      },
      error: (err) => {
        this.submittingId = '';
        this.actionError = err?.error?.message || '确认失败，请检查网络后重试';
      },
    });
  }

  aiModeText(): string {
    if (!this.aiDraft) return '';
    return aiModeLabel(this.aiDraft.mode) +
      (this.aiDraft.mode === 'llm' && this.aiDraft.model ? ` · ${this.aiDraft.model}` : '');
  }

  /** AI 交接草稿生成：成功后填入创建表单整单备注（超限则保留草稿待删减）。 */
  genAiHandover(): void {
    if (this.aiBusy || this.creating) return;
    this.aiBusy = true;
    this.aiError = '';
    this.aiFeedback = '';
    this.api.aiHandoverDraft().subscribe({
      next: (res) => {
        this.aiBusy = false;
        if (res.code !== 0) {
          this.aiError = res.message || '交接草稿生成失败，已有内容已保留，请重试';
          return;
        }
        const r = res.data || {};
        this.aiDraft = {
          mode: r.mode || '', model: r.model || '',
          note: formatEmbeddedDates(r.note || ''),
          counts: aiCountsRows(r.counts),
          draft: (r.draftText || '').trim(),
        };
        if (this.aiDraft.draft) this.fillAiHandover(true);
        else this.aiFeedback = '未生成交接草稿，当前可能暂无待交接事项。';
      },
      error: (err) => {
        this.aiBusy = false;
        this.aiError = err?.error?.message || '交接草稿生成失败，已有内容已保留，请检查网络后重试';
      },
    });
  }

  /**
   * 填入整单备注：已有手写备注时追加不覆盖；上一版 AI 草稿段替换，
   * 避免编辑/重新生成后新旧两版叠加。合并后超 1000 字不填入并打开表单供删减。
   */
  fillAiHandover(silent = false): void {
    const draft = (this.aiDraft?.draft || '').trim();
    if (!draft) {
      if (!silent) this.aiError = '暂无草稿可填入。';
      return;
    }
    const cur = this.form.note.trim();
    const prev = this.aiFilledDraft.trim();
    let next: string;
    if (!cur || cur === draft) next = draft;
    else if (prev && cur.includes(prev)) next = cur.replace(prev, draft);
    else if (cur.includes(draft)) next = cur;
    else next = `${cur}\n${draft}`;
    const over = lengthError(next, 1000, '整单备注');
    if (over) {
      this.showForm = true;
      this.aiFeedback = '';
      this.aiError = `${over}，请在草稿区或整单备注中删减后再填入（草稿已保留，未填入）。`;
      return;
    }
    this.form.note = next;
    this.aiFilledDraft = draft;
    this.showForm = true;
    this.aiError = '';
    this.aiFeedback = '草稿已填入整单备注，未发出，请补齐接收人与事项后人工发出。';
  }

  async copyAiDraft(): Promise<void> {
    const ok = await copyAiText(this.aiDraft?.draft || '');
    this.aiFeedback = ok ? '交接草稿已复制。' : '复制失败，请长按或选中文本手动复制。';
    if (ok) this.aiError = '';
  }

  toggleForm(): void {
    this.showForm = !this.showForm;
    this.formError = '';
    if (this.showForm && !this.form.shiftDate) {
      this.form.shiftDate = this.today();
    }
  }

  addItem(): void {
    this.form.items.push(emptyItem());
  }

  removeItem(index: number): void {
    if (this.form.items.length <= 1) return;
    this.form.items.splice(index, 1);
  }

  create(): void {
    if (this.creating || this.aiBusy) return;
    const lengthChecks: [string, string, number, string][] = [
      ['toStaff', this.form.toStaff, 50, '接收人姓名'],
      ['toStaffId', this.form.toStaffId, 50, '接收人工号'],
      ['note', this.form.note, 1000, '备注'],
      ...this.form.items.flatMap((it, i): [string, string, number, string][] => [
        [`itemTitle${i}`, it.title, 200, `第 ${i + 1} 条事项标题`],
        [`itemDetail${i}`, it.detail, 1000, `第 ${i + 1} 条事项详情`],
        [`itemOper${i}`, it.operId, 100, `第 ${i + 1} 条关联手术编号`],
      ]),
    ];
    for (const [field, value, max, label] of lengthChecks) {
      const over = lengthError(value, max, label);
      if (over) { this.invalidField = field; this.formError = over; return; }
    }
    this.invalidField = '';
    const toStaff = this.form.toStaff.trim();
    if (!toStaff) {
      this.formError = '请填写接收人姓名。';
      return;
    }
    if (this.myName && toStaff === this.myName) {
      this.formError = '接收人不能是自己，请填写接班同事姓名。';
      return;
    }
    const items: HandoverItem[] = [];
    for (let i = 0; i < this.form.items.length; i++) {
      const it = this.form.items[i];
      const title = it.title.trim();
      if (!title) {
        this.formError = `第 ${i + 1} 条事项标题不能为空。`;
        return;
      }
      items.push({
        title,
        detail: it.detail.trim() || undefined,
        priority: it.priority,
        operId: it.operId.trim() || undefined,
      });
    }
    this.creating = true;
    this.formError = '';
    this.actionError = '';
    this.actionDone = '';
    this.api
      .createHandover({
        toStaff,
        toStaffId: this.form.toStaffId.trim() || undefined,
        shiftDate: this.form.shiftDate || undefined,
        note: this.form.note.trim() || undefined,
        items,
      })
      .subscribe({
        next: (res) => {
          this.creating = false;
          if (res.code === 0) {
            this.form = {
              toStaff: '',
              toStaffId: '',
              shiftDate: this.today(),
              note: '',
              items: [emptyItem()],
            };
            this.showForm = false;
            this.aiFilledDraft = '';
            this.actionDone = `交接已发出，等待 ${toStaff} 确认接收。`;
            // 切到“我发出的”并刷新，刚发出的排在最前
            if (this.box !== 'out') {
              this.box = 'out';
              void this.router.navigate([], {
                relativeTo: this.route,
                queryParams: { box: 'out' },
                queryParamsHandling: 'merge',
                replaceUrl: true,
              });
            }
            this.load();
          } else {
            this.formError = res.message || '发出失败，请重试（填写内容已保留）';
          }
        },
        error: (err) => {
          this.creating = false;
          this.formError =
            err?.error?.message || '发出失败，请检查网络后重试（填写内容已保留）';
        },
      });
  }

  itemConfirmed(item: HandoverItem): boolean {
    return !!item.confirmedAt || !!item.confirmedBy;
  }

  confirmedItemCount(h: Handover): number {
    return (h.items || []).filter((i) => this.itemConfirmed(i)).length;
  }

  allItemsConfirmed(h: Handover): boolean {
    const items = h.items || [];
    return items.length > 0 && items.every((i) => this.itemConfirmed(i));
  }

  /** 逐项确认：仅接收人本人，未确认事项可逐条确认留痕。 */
  confirmItem(h: Handover, item: HandoverItem, index: number): void {
    const key = `${h.id}:${index}`;
    if (this.confirmingItemKey || this.itemConfirmed(item) || !this.canConfirm(h)) return;
    this.confirmingItemKey = key;
    this.actionError = '';
    this.actionDone = '';
    this.api.confirmHandoverItem(h.id, index).subscribe({
      next: (res) => {
        this.confirmingItemKey = '';
        if (res.code === 0) {
          item.confirmedBy = res.data?.confirmedBy || this.myName || item.confirmedBy;
          item.confirmedAt = res.data?.confirmedAt || new Date().toISOString();
          if (res.data?.status) h.status = res.data.status;
          if (this.allItemsConfirmed(h) && !this.isConfirmed(h)) {
            h.status = 'confirmed';
            h.confirmedBy = this.myName || h.confirmedBy;
            h.confirmedAt = item.confirmedAt;
            if (this.pendingInCount !== null && this.pendingInCount > 0) {
              this.pendingInCount -= 1;
            }
          }
          this.actionDone = this.allItemsConfirmed(h)
            ? '全部事项已确认，交接完成。'
            : `事项 ${index + 1} 已确认（${this.confirmedItemCount(h)}/${(h.items || []).length}）。`;
        } else {
          this.actionError = res.message || '逐项确认失败，请重试';
        }
      },
      error: (err) => {
        this.confirmingItemKey = '';
        this.actionError = err?.error?.message || '逐项确认失败，请检查网络后重试';
      },
    });
  }
}
