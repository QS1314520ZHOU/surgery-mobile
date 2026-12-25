import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, tap } from 'rxjs';
import { UnreadService } from './unread.service';

/** 创建类请求幂等键：前端生成 UUID，后端按 idempotencyKey 去重防重复落库。 */
export function withIdem<T extends object>(body: T): T & { idempotencyKey: string } {
  const existing = (body as { idempotencyKey?: string }).idempotencyKey;
  const uuid = typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
        const r = Math.random() * 16 | 0;
        return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16);
      });
  return { ...body, idempotencyKey: existing || uuid };
}

export interface ApiResponse<T> { code:number; message:string; data:T; }
export interface BindReq { visitID:string; name:string; idCardLast4:string; phone?:string; smsCode?:string; }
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
  /** 排班变更等重要通知需患者确认回执 */
  needAck?:boolean; ackedAt?:string|null;
}
export interface PublishedPrepItem { title:string; detail?:string; }
export interface PreopAnswers {
  allergy:string; medication:string; fasting:string;
  smoking:string; chronic:string; note?:string;
}
export type PreopReviewStatus='pending'|'reviewed'|'approved'|'need_more'|string;
export interface PreopQuestionnaire {
  id?:string; operId?:string; answers?:PreopAnswers;
  /** 后端无问卷时返回 {submitted:false,answers:null,reviewStatus:null}，不是已提交。 */
  submitted?:boolean;
  reviewStatus?:PreopReviewStatus; reviewComment?:string;
  /** 后端审核意见字段名为 comment（reviewComment 为前端归一化名）。 */
  comment?:string|null;
  reviewedBy?:string; reviewedAt?:string;
  submittedAt?:string; createdAt?:string; updatedAt?:string;
}
export interface RehabDiaryEntry {
  id?:string; operId?:string; operName?:string; surgeryName?:string;
  pain?:number; activity?:string; note?:string;
  createdAt?:string; submittedAt?:string;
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
  /** 医护针对本台手术发布的准备事项，与通用清单区分 */
  publishedItems?:PublishedPrepItem[]; publishedBy?:string; publishedAt?:string;
  /** 医护发布版本与患者对该版本的确认状态（与通用清单 acknowledgedAt 独立）。 */
  publishedVersion?:number|null; publishedAckAt?:string|null;
  publishedAckStatus?:'pending'|'acknowledged'|string|null;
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
export type FamilyShareScope='progress'|'progress_waiting';
export type FamilyShareStatus='active'|'expired'|'revoked'|string;
export interface FamilyShare {
  shareToken:string; operId:string; scope:FamilyShareScope|string;
  expiresAt?:string; createdAt?:string; status:FamilyShareStatus;
  surgeryName?:string; operName?:string;
}
export interface CreateFamilyShareReq {
  operId:string; scope:FamilyShareScope; expiresInHours:number;
}
export interface FamilyViewNode { label:string; time?:string|null; done:boolean; }
export interface FamilyView {
  patientNameMasked:string; surgeryName?:string; phaseLabel:string;
  roomName?:string; planTime?:string; estimatedEndTime?:string;
  updatedAt?:string; scope?:FamilyShareScope|string; expiresAt?:string;
  nodes:FamilyViewNode[]; status?:FamilyShareStatus;
  /** scope=progress_waiting 时后端返回的等候提示。 */
  waitingTip?:string;
}
export interface SurveyTask {
  operId:string; surgeryName?:string; planTime?:string;
  status:'pending'|'submitted'|string; dueAt?:string; submittedAt?:string|null;
}
export interface AppHelpSource {
  id?:string; title:string; version?:string|number; updatedAt?:string;
  reviewed?:boolean; reviewStatus?:string; source?:string;
}
export interface AppHelpData {
  mode:string; model?:string; answer:string; sources?:AppHelpSource[];
}
export interface KnowledgeItem {
  id:string; title:string; snippet:string; body?:string; stage?:string;
  source?:string; version?:string|number; updatedAt?:string;
  reviewed?:boolean; reviewStatus?:string; score?:number;
}
export interface PlatformConfig {
  wechatMiniEnabled?:boolean;
  subscribeTemplates?:string[];
  note?:string;
  miniProgramEnabled?:boolean;
  subscribeMessageEnabled?:boolean;
  subscribeTemplateIds?:string[];
  templates?:Record<string,string>|string[];
  platform?:string;
}
export interface ConsultMessage {
  id?:string; operId?:string|null; operName?:string; surgeryName?:string;
  content:string; status?:'pending'|'replied'|string;
  reply?:string|null; repliedBy?:string|null; repliedAt?:string|null;
  createdAt?:string; submittedAt?:string; disclaimer?:string;
}
export interface ConsultMessagesData {
  list:ConsultMessage[]; disclaimer?:string;
}
export interface RealtimeEvent {
  type?:string; title?:string; content?:string; time?:string; operId?:string;
  [key:string]:unknown;
}
export interface PatientEventsData {
  /** 后端 serverTime 为 epoch 毫秒数，下次轮询原样作 since 传回。 */
  serverTime?:number; events?:RealtimeEvent[]; unreadCount?:number;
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

  sendSms(req:Pick<BindReq,'visitID'|'name'|'idCardLast4'|'phone'>){ return this.http.post<ApiResponse<{demoCode?:string;maskedPhone:string;expiresInSeconds?:number;resendAfterSeconds?:number}>>('/api/patient/sms/send',req); }
  bind(req:BindReq){ return this.http.post<ApiResponse<{token:string;profile:Record<string,unknown>}>>('/api/patient/bind',req); }
  surgeries(){ return this.http.get<ApiResponse<SurgerySummary[]>>('/api/patient/surgeries'); }
  progress(operId:string){ return this.http.get<ApiResponse<Progress>>('/api/patient/surgeries/progress',{params:{operId}}); }
  prep(operId:string){ return this.http.get<ApiResponse<Prep>>('/api/patient/surgeries/prep',{params:{operId}}); }
  ackPrep(operId:string, contentVersion?:string|number, publishedVersion?:number|null){
    // 显式带上所见发布版本：确认期间医护发新版时，不把未见过的新版记为已确认。
    return this.http.post<ApiResponse<{ok:boolean;acknowledgedAt?:string;publishedVersion?:number|null}>>(
      '/api/patient/surgeries/prep/ack',
      publishedVersion==null ? {operId,contentVersion} : {operId,contentVersion,publishedVersion});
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
  /** 重要通知确认回执（如排班变更），与已读相互独立。 */
  ackMessage(id:string){
    return this.http.post<ApiResponse<{ok:boolean;ackedAt?:string}>>(
      `/api/patient/messages/${encodeURIComponent(id)}/ack`,{});
  }
  /** 术前问卷：GET 返回单条或 {list} 均兼容，调用方归一化。 */
  preopQuestionnaire(operId?:string){
    return this.http.get<ApiResponse<PreopQuestionnaire|{list:PreopQuestionnaire[]}|null>>(
      '/api/patient/preop-questionnaire',{params:operId?{operId}:{}});
  }
  submitPreopQuestionnaire(operId:string, answers:PreopAnswers, idempotencyKey?:string){
    return this.http.post<ApiResponse<PreopQuestionnaire>>(
      '/api/patient/preop-questionnaire',withIdem({operId,answers,idempotencyKey}));
  }
  /** 后端 operId 必填（无参 400），调用方须先定 operId 再调。 */
  rehabDiary(operId:string){
    return this.http.get<ApiResponse<{list:RehabDiaryEntry[]}|RehabDiaryEntry[]>>(
      '/api/patient/rehab-diary',{params:{operId}});
  }
  submitRehabDiary(entry:{operId:string;pain:number;activity:string;note?:string}, idempotencyKey?:string){
    return this.http.post<ApiResponse<RehabDiaryEntry>>('/api/patient/rehab-diary',withIdem({...entry,idempotencyKey}));
  }
  profile(){
    return this.http.get<ApiResponse<Profile>>('/api/patient/profile').pipe(
      tap(res=>{ if(res.code===0 && res.data.unreadCount!==undefined) this.unread.set(res.data.unreadCount); })
    );
  }
  unbind(){ return this.http.post<ApiResponse<{ok:boolean}>>('/api/patient/unbind',{}); }
  surveys(){ return this.http.get<ApiResponse<{list:SurveyHistory[]}>>('/api/patient/surveys'); }
  submitSurvey(payload:SurveyPayload){
    return this.http.post<ApiResponse<{ok:boolean;thanks?:string}>>('/api/patient/surveys',withIdem(payload));
  }
  waiting(operId:string){
    return this.http.get<ApiResponse<WaitingInfo>>('/api/patient/surgeries/waiting',{params:{operId}});
  }
  consult(operId:string){
    return this.http.get<ApiResponse<ConsultInfo>>('/api/patient/surgeries/consult',{params:{operId}});
  }
  /** 医护咨询留言（非急诊通道）：列表含回复状态与免责声明。 */
  consultMessages(){
    return this.http.get<ApiResponse<ConsultMessagesData|ConsultMessage[]>>('/api/patient/consult-messages');
  }
  submitConsultMessage(content:string, operId?:string, idempotencyKey?:string){
    return this.http.post<ApiResponse<ConsultMessage>>('/api/patient/consult-messages',
      withIdem(operId ? {operId,content,idempotencyKey} : {content,idempotencyKey}));
  }
  familyShares(){
    return this.http.get<ApiResponse<{list:FamilyShare[]}>>('/api/patient/family-shares');
  }
  createFamilyShare(req:CreateFamilyShareReq, idempotencyKey?:string){
    return this.http.post<ApiResponse<FamilyShare>>('/api/patient/family-shares',withIdem({...req,idempotencyKey}));
  }
  revokeFamilyShare(shareToken:string){
    return this.http.post<ApiResponse<{ok:boolean;status?:string}>>(
      `/api/patient/family-shares/${encodeURIComponent(shareToken)}/revoke`,{});
  }
  familyView(shareToken:string){
    return this.http.get<ApiResponse<FamilyView>>(`/api/family/${encodeURIComponent(shareToken)}`);
  }
  surveyTasks(){
    return this.http.get<ApiResponse<{list:SurveyTask[]}>>('/api/patient/surveys/tasks');
  }
  appHelp(question:string){
    return this.http.post<ApiResponse<AppHelpData>>('/api/app-help',{question,role:'patient'});
  }
  knowledgeSearch(q:string){
    return this.http.get<ApiResponse<{list:KnowledgeItem[]}>>('/api/patient/knowledge/search',{params:{q}});
  }
  /** 实时事件增量轮询：since 为上次 serverTime，首次不传只建立基线。 */
  events(since?:number){
    return this.http.get<ApiResponse<PatientEventsData>>('/api/patient/events',
      {params: since ? {since} : {}});
  }
  /** 平台配置（小程序/订阅消息是否开通）；接口未上线时调用方静默兜底。 */
  platformConfig(){
    return this.http.get<ApiResponse<PlatformConfig>>('/api/platform/config');
  }
}
