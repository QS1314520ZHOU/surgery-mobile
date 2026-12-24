import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T;
}

export interface BindReq {
  visitID: string;
  name: string;
  idCardLast4?: string;
  smsCode?: string;
}

export interface SurgerySummary {
  operId: string;
  name?: string;
  operName?: string;
  srcDeptName?: string;
  planTime?: string;
  operRoom?: string;
  operIndex?: string;
  scheduleFlag?: string;
  urgent?: boolean;
  phase?: string;
  phaseLabel?: string;
}

export interface TimelineNode {
  id: string;
  label: string;
  time: string | null;
  done: boolean;
}

export interface Progress {
  operId: string;
  phase: string;
  phaseLabel: string;
  nodes: TimelineNode[];
  planTime?: string;
  operRoom?: string;
  estimatedEndTime?: string;
  urgent?: boolean;
  patient?: Record<string, unknown>;
}

export interface EducationItem {
  id: string;
  title: string;
  body: string;
}

export interface MessageItem {
  id: string;
  title: string;
  content: string;
  time: string;
}

export interface PrepChecklistItem {
  id: string;
  title: string;
  detail: string;
  critical: boolean;
}

export interface Prep {
  operId: string;
  phase: string;
  phaseLabel: string;
  stageTitle: string;
  stageBody: string;
  fasting?: {
    planTime?: string;
    noFoodBy?: string;
    noWaterBy?: string;
    foodCutoffPassed?: boolean;
    waterCutoffPassed?: boolean;
    minutesUntilNoFood?: number;
    minutesUntilNoWater?: number;
    hoursUntilNoFood?: number;
    minutesRemainNoFood?: number;
  };
  checklist: PrepChecklistItem[];
  postOp?: {
    hasAnalgesiaPump?: boolean;
    analgesiaMethod?: string | null;
    tips: string[];
  };
  operName?: string;
  operRoom?: string;
  urgent?: boolean;
  patient?: Record<string, unknown>;
}

@Injectable({ providedIn: 'root' })
export class ApiService {
  private http = inject(HttpClient);

  sendSms(req: BindReq): Observable<ApiResponse<{ demoCode: string; maskedPhone: string }>> {
    return this.http.post<ApiResponse<{ demoCode: string; maskedPhone: string }>>('/api/patient/sms/send', req);
  }

  bind(req: BindReq): Observable<ApiResponse<{ token: string; profile: Record<string, unknown> }>> {
    return this.http.post<ApiResponse<{ token: string; profile: Record<string, unknown> }>>('/api/patient/bind', req);
  }

  surgeries(): Observable<ApiResponse<SurgerySummary[]>> {
    return this.http.get<ApiResponse<SurgerySummary[]>>('/api/patient/surgeries');
  }

  progress(operId: string): Observable<ApiResponse<Progress>> {
    return this.http.get<ApiResponse<Progress>>('/api/patient/surgeries/progress', {
      params: { operId },
    });
  }

  prep(operId: string): Observable<ApiResponse<Prep>> {
    return this.http.get<ApiResponse<Prep>>('/api/patient/surgeries/prep', {
      params: { operId },
    });
  }

  education(): Observable<ApiResponse<{ items: EducationItem[] }>> {
    return this.http.get<ApiResponse<{ items: EducationItem[] }>>('/api/patient/education');
  }

  messages(): Observable<ApiResponse<{ list: MessageItem[] }>> {
    return this.http.get<ApiResponse<{ list: MessageItem[] }>>('/api/patient/messages');
  }
}
