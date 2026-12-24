import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T;
}

export interface ScheduleRow {
  operId: string;
  planTime?: string;
  operRoom?: string;
  operIndex?: string;
  scheduleFlag?: string;
  mazuiMethod?: string;
  name?: string;
  sex?: string;
  strAge?: string;
  urgent?: boolean;
  operName?: string;
  srcDeptName?: string;
  shuQianZhenDuan?: string;
  phaseLabel?: string;
}

export interface PatientRow extends ScheduleRow {
  visitID?: string;
  asa?: string;
  BMI?: string;
}

export interface TimelineNode {
  id: string;
  label: string;
  time: string | null;
  done: boolean;
}

export interface PatientDetail {
  operId: string;
  patient?: Record<string, unknown>;
  applied?: Record<string, unknown>;
  schedule?: Record<string, unknown>;
  timeline?: { phaseLabel?: string; nodes?: TimelineNode[]; estimatedEndTime?: string };
  mazuiSummary?: Record<string, unknown>;
}

export interface StatsData {
  operationTotal: number;
  mazuiDanTotal: number;
  urgentCount: number;
  todaySchedule: number;
  cancelReasons: { reason: string; count: number }[];
  dailyVolume: { date: string; count: number }[];
}

export interface TodaySummary {
  date: string;
  total: number;
  done: number;
  inProgress: number;
  pending: number;
  urgent: number;
  completionRate: number;
  next?: {
    name?: string;
    operName?: string;
    operRoom?: string;
    planTime?: string;
    phaseLabel?: string;
    urgent?: boolean;
  } | null;
  list: ScheduleRow[];
  urgentRate7d?: { total: number; urgent: number; rate: number };
}

export interface DocSection {
  title: string;
  rows: { label: string; value: string }[];
}

export interface StructuredDoc {
  type: string;
  operId: string;
  found: boolean;
  title: string;
  sections: DocSection[];
}

@Injectable({ providedIn: 'root' })
export class ApiService {
  private http = inject(HttpClient);

  login(loginName: string, password: string): Observable<ApiResponse<{ token: string; user: Record<string, unknown> }>> {
    return this.http.post<ApiResponse<{ token: string; user: Record<string, unknown> }>>('/api/staff/login', {
      loginName,
      password,
    });
  }

  today(): Observable<ApiResponse<TodaySummary>> {
    return this.http.get<ApiResponse<TodaySummary>>('/api/staff/today');
  }

  schedule(date?: string): Observable<ApiResponse<{ date: string; list: ScheduleRow[]; total: number }>> {
    return this.http.get<ApiResponse<{ date: string; list: ScheduleRow[]; total: number }>>('/api/staff/schedule', {
      params: date ? { date } : {},
    });
  }

  patients(q?: string): Observable<ApiResponse<{ list: PatientRow[]; total: number }>> {
    return this.http.get<ApiResponse<{ list: PatientRow[]; total: number }>>('/api/staff/patients', {
      params: q ? { q } : {},
    });
  }

  patientDetail(operId: string): Observable<ApiResponse<PatientDetail>> {
    return this.http.get<ApiResponse<PatientDetail>>(`/api/staff/patients/${operId}`);
  }

  document(operId: string, type: string): Observable<ApiResponse<StructuredDoc>> {
    return this.http.get<ApiResponse<StructuredDoc>>(
      `/api/staff/patients/${operId}/documents/${type}`
    );
  }

  stats(): Observable<ApiResponse<StatsData>> {
    return this.http.get<ApiResponse<StatsData>>('/api/staff/stats');
  }

  emergency(): Observable<ApiResponse<{ list: ScheduleRow[]; total: number }>> {
    return this.http.get<ApiResponse<{ list: ScheduleRow[]; total: number }>>('/api/staff/emergency');
  }

  myCases(): Observable<ApiResponse<{ list: ScheduleRow[]; total: number; staffName: string }>> {
    return this.http.get<ApiResponse<{ list: ScheduleRow[]; total: number; staffName: string }>>(
      '/api/staff/my-cases'
    );
  }

  notifications(): Observable<ApiResponse<{ list: { id: string; title: string; body: string; level: string; time: string }[] }>> {
    return this.http.get<ApiResponse<{ list: { id: string; title: string; body: string; level: string; time: string }[] }>>(
      '/api/staff/notifications'
    );
  }

  listChecks(operId: string): Observable<ApiResponse<{ list: { item: string; checked: boolean }[] }>> {
    return this.http.get<ApiResponse<{ list: { item: string; checked: boolean }[] }>>(
      `/api/staff/patients/${operId}/checks`
    );
  }

  saveCheck(operId: string, item: string, checked: boolean): Observable<ApiResponse<{ ok: boolean }>> {
    return this.http.post<ApiResponse<{ ok: boolean }>>(`/api/staff/patients/${operId}/checks`, {
      item,
      checked,
    });
  }
}
