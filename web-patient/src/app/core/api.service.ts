import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, tap } from 'rxjs';
import { UnreadService } from './unread.service';

export interface ApiResponse<T> { code:number; message:string; data:T; }
export interface BindReq { visitID:string; name:string; idCardLast4?:string; smsCode?:string; }
export interface SurgerySummary {
  operId:string; name?:string; operName?:string; srcDeptName?:string; planTime?:string;
  operRoom?:string; operIndex?:string; scheduleFlag?:string; urgent?:boolean;
  phase?:string; phaseLabel?:string;
}
export interface TimelineNode { id:string; label:string; time:string|null; done:boolean; }
export interface Progress {
  operId:string; phase:string; phaseLabel:string; nodes:TimelineNode[]; planTime?:string;
  operRoom?:string; estimatedEndTime?:string; urgent?:boolean; updatedAt?:string;
  patient?:Record<string,unknown>;
}
export type EducationStage='preop'|'day'|'postop'|'all';
export interface EducationItem {
  id:string; title:string; body:string; stage?:string; source?:string;
  updatedAt?:string; reviewed?:boolean;
}
export interface MessageItem {
  id:string; type?:string; title:string; content:string; time:string;
  read?:boolean; operId?:string;
}
export interface PrepChecklistItem { id:string; title:string; detail:string; critical:boolean; }
export interface Prep {
  operId:string; phase:string; phaseLabel:string; stageTitle:string; stageBody:string;
  source?:string; updatedAt?:string; contentVersion?:string|number;
  acknowledgedAt?:string|null; staffVerifiedAt?:string|null;
  fasting?:{ planTime?:string; noFoodBy?:string; noWaterBy?:string; foodCutoffPassed?:boolean;
    waterCutoffPassed?:boolean; minutesUntilNoFood?:number; minutesUntilNoWater?:number;
    hoursUntilNoFood?:number; minutesRemainNoFood?:number; };
  checklist:PrepChecklistItem[];
  postOp?:{ hasAnalgesiaPump?:boolean; analgesiaMethod?:string|null; tips:string[]; };
  operName?:string; operRoom?:string; urgent?:boolean; patient?:Record<string,unknown>;
}
export interface Profile {
  name?:string; visitID?:string; patientID?:string; boundAt?:string; surgeryCount?:number;
  bindingStatus?:string; surveyCount?:number; unreadCount?:number;
}
export interface SurveyPayload {
  operId:string; painScore:number; nausea:string; mobility:string; sleep:string;
  comment?:string; idempotencyKey:string;
}
export interface SurveyHistory {
  id:string; operId?:string; operName?:string; painScore?:number; nausea?:string;
  mobility?:string; sleep?:string; comment?:string; submittedAt?:string; createdAt?:string;
}
export interface WaitingInfo {
  maskedName:string; phaseLabel:string; phase:string; operRoom?:string; operIndex?:string;
  planTime?:string; estimatedEndTime?:string; urgent?:boolean; srcDeptName?:string;
  scheduleFlag?:string; nodes:{label:string;done:boolean;time?:string}[]; updatedAt?:string;
}
export interface ConsultInfo {
  operId:string; patient?:Record<string,unknown>; operName?:string; diagnosis?:string;
  mazuiMethodHis?:string; operLevel?:string;
  anesSummary:{label:string;value:string}[]; labs:{label:string;value:string}[]; note?:string;
}

@Injectable({providedIn:'root'})
export class ApiService {
  private http=inject(HttpClient);
  private unread=inject(UnreadService);

  sendSms(req:BindReq){ return this.http.post<ApiResponse<{demoCode:string;maskedPhone:string}>>('/api/patient/sms/send',req); }
  bind(req:BindReq){ return this.http.post<ApiResponse<{token:string;profile:Record<string,unknown>}>>('/api/patient/bind',req); }
  surgeries(){ return this.http.get<ApiResponse<SurgerySummary[]>>('/api/patient/surgeries'); }
  progress(operId:string){ return this.http.get<ApiResponse<Progress>>('/api/patient/surgeries/progress',{params:{operId}}); }
  prep(operId:string){ return this.http.get<ApiResponse<Prep>>('/api/patient/surgeries/prep',{params:{operId}}); }
  ackPrep(operId:string, contentVersion?:string|number){
    return this.http.post<ApiResponse<{ok:boolean;acknowledgedAt?:string}>>('/api/patient/surgeries/prep/ack',{operId,contentVersion});
  }
  education(stage:EducationStage='all'){
    return this.http.get<ApiResponse<{items:EducationItem[]}>>('/api/patient/education',{params:{stage}});
  }
  messages(){
    return this.http.get<ApiResponse<{list:MessageItem[];unreadCount?:number}>>('/api/patient/messages').pipe(
      tap(res=>{ if(res.code===0) this.unread.set(res.data.unreadCount ?? (res.data.list||[]).filter(m=>!m.read).length); })
    );
  }
  markMessageRead(id:string){
    return this.http.post<ApiResponse<{ok:boolean;unreadCount?:number}>>(`/api/patient/messages/${encodeURIComponent(id)}/read`,{}).pipe(
      tap(res=>{ if(res.code===0){ if(res.data?.unreadCount!==undefined) this.unread.set(res.data.unreadCount); else this.unread.decrement(); } })
    );
  }
  profile(){
    return this.http.get<ApiResponse<Profile>>('/api/patient/profile').pipe(
      tap(res=>{ if(res.code===0 && res.data.unreadCount!==undefined) this.unread.set(res.data.unreadCount); })
    );
  }
  unbind(){ return this.http.post<ApiResponse<{ok:boolean}>>('/api/patient/unbind',{}); }
  surveys(){ return this.http.get<ApiResponse<{list:SurveyHistory[]}>>('/api/patient/surveys'); }
  submitSurvey(payload:SurveyPayload){
    return this.http.post<ApiResponse<{ok:boolean;thanks?:string}>>('/api/patient/surveys',payload);
  }
  waiting(operId:string){
    return this.http.get<ApiResponse<WaitingInfo>>('/api/patient/surgeries/waiting',{params:{operId}});
  }
  consult(operId:string){
    return this.http.get<ApiResponse<ConsultInfo>>('/api/patient/surgeries/consult',{params:{operId}});
  }
  appHelp(question:string){
    return this.http.post<ApiResponse<{mode:string;answer:string}>>('/api/app-help',{question,role:'patient'});
  }
}
