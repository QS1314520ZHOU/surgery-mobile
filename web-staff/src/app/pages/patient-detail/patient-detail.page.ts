import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import {
  ApiService,
  PatientDetail,
  TimelineNode,
  StructuredDoc,
} from '../../core/api.service';

@Component({
  selector: 'app-patient-detail',
  imports: [DatePipe, RouterLink],
  templateUrl: './patient-detail.page.html',
  styleUrl: './patient-detail.page.scss',
})
export class PatientDetailPage implements OnInit {
  private api = inject(ApiService);
  private route = inject(ActivatedRoute);

  operId = '';
  detail: PatientDetail | null = null;
  docType = '';
  doc: StructuredDoc | null = null;
  docLoading = false;
  error = '';
  checks: { item: string; checked: boolean }[] = [];
  readonly checkItems = [
    '身份/腕带核对',
    '禁食禁饮确认',
    '过敏史复核',
    '麻醉方式知情',
    '术前用药确认',
    '设备与抢救车就绪',
  ];

  readonly docTypes = [
    { key: 'mazuiDan', label: '麻醉单' },
    { key: 'shuQianDan', label: '术前单' },
    { key: 'fuSuDan', label: '复苏单' },
    { key: 'shuHouZhenTongPeiFang', label: '术后镇痛' },
  ];

  ngOnInit(): void {
    this.operId = this.route.snapshot.paramMap.get('operId') || '';
    this.api.patientDetail(this.operId).subscribe({
      next: (res) => {
        if (res.code === 0) this.detail = res.data;
        else this.error = res.message;
      },
      error: (err) => (this.error = err?.error?.message || '加载失败'),
    });
    this.api.listChecks(this.operId).subscribe({
      next: (res) => {
        if (res.code === 0) {
          this.checks = (res.data.list || []).map((c) => ({
            item: c.item,
            checked: !!c.checked,
          }));
        }
      },
    });
  }

  isChecked(item: string): boolean {
    return !!this.checks.find((c) => c.item === item)?.checked;
  }

  toggleCheck(item: string): void {
    const next = !this.isChecked(item);
    this.api.saveCheck(this.operId, item, next).subscribe({
      next: (res) => {
        if (res.code === 0) {
          const exist = this.checks.find((c) => c.item === item);
          if (exist) exist.checked = next;
          else this.checks.push({ item, checked: next });
        }
      },
    });
  }

  loadDoc(type: string): void {
    if (this.docType === type && this.doc) {
      this.docType = '';
      this.doc = null;
      return;
    }
    this.docType = type;
    this.doc = null;
    this.docLoading = true;
    this.api.document(this.operId, type).subscribe({
      next: (res) => {
        this.docLoading = false;
        if (res.code === 0) this.doc = res.data;
        else this.error = res.message;
      },
      error: () => {
        this.docLoading = false;
        this.error = '文书加载失败';
      },
    });
  }

  nodes(): TimelineNode[] {
    return this.detail?.timeline?.nodes || [];
  }

  pv(path: string): string {
    const d = this.detail as unknown as Record<string, Record<string, unknown>> | null;
    if (!d) return '—';
    const parts = path.split('.');
    let cur: unknown = d;
    for (const p of parts) {
      if (cur == null || typeof cur !== 'object') return '—';
      cur = (cur as Record<string, unknown>)[p];
    }
    if (cur == null || cur === '') return '—';
    return String(cur);
  }
}
