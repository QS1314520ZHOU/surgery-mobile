import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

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

export type RateValue =
  | number
  | {
      rate?: number;
      numerator?: number;
      denominator?: number;
      count?: number;
      total?: number;
    };

export type StatsDays = 7 | 14 | 30;

export interface StatsMetric {
  key: string;
  label: string;
  numerator?: number;
  denominator?: number;
  /** 0-1 或百分比，分母为 0 时可能为 null/缺失。 */
  rate?: number | null;
  definition?: string;
}

export interface StatsData {
  operationTotal: number;
  mazuiDanTotal: number;
  urgentCount: number;
  todaySchedule: number;
  cancelReasons: { reason: string; count: number; rate?: number | null }[];
  dailyVolume: { date: string; count: number }[];
  /** 急诊占比：数值（0-1 或百分比）或带分子/分母的对象，兼容后端演进。 */
  urgentRate?: RateValue;
  /** 文书完成率：同上。 */
  documentRate?: RateValue;
  /** 第三阶段质控指标（带口径定义），旧后端可能缺失。 */
  metrics?: StatsMetric[];
  deptVolume?: { dept: string; count: number }[];
  roomUtilization?: RoomUtilization[];
  workload?: WorkloadData;
  cancelReasonNote?: string;
  trend?: TrendPoint[];
  meta?: {
    period?: string;
    days?: number;
    from?: string;
    to?: string;
    timezone?: string;
    source?: string;
    generatedAt?: string;
    definition?: string;
  };
}

export interface PersonWorkload {
  staffName: string;
  visitAssigned?: number;
  visitCompleted?: number;
  taskClaimed?: number;
  taskProcessed?: number;
  checkConfirmed?: number;
  handoverConfirmed?: number;
  consultReplied?: number;
  prepPublished?: number;
  total?: number;
}

export interface WorkloadData {
  byDept?: { dept: string; count: number }[];
  byRoom?: { room: string; count: number }[];
  byPerson?: { available?: boolean; list?: PersonWorkload[]; note?: string };
  occupancy?: {
    available?: boolean; samples?: number; excluded?: number;
    avgMinutes?: number | null; medianMinutes?: number | null; definition?: string;
  };
  utilizationNote?: string;
}

export interface WorkSummarySection {
  key: string;
  label: string;
  entry: string;
  count: number;
  pendingCount: number;
  items?: unknown[];
}

export interface WorkSummaryData {
  date?: string;
  timeRange?: { from?: string; to?: string; timezone?: string };
  mode?: string;
  aiSummary?: string;
  model?: string;
  summary?: string;
  pendingCount?: number;
  overdueCount?: number;
  highPriorityCount?: number;
  sections?: WorkSummarySection[];
  generatedAt?: string;
  note?: string;
}

export interface StatsQueryData {
  recognized: boolean;
  parseMode?: string;
  question?: string;
  days?: number;
  metricKey?: string;
  matchedKeyword?: string;
  dept?: string;
  deptMatched?: boolean;
  conditions?: { metricKey?: string; days?: number; dept?: string };
  result?: unknown;
  meta?: StatsData['meta'];
  cancelReasonNote?: string;
  note?: string;
  message?: string;
  options?: { metricKey: string; label: string; example: string }[];
}

export interface RoomUtilization {
  room: string;
  count?: number;
  avgTurnoverMinutes?: number | null;
  turnoverSamples?: number;
  definition?: string;
}

export interface TrendPoint {
  date: string;
  urgentRate?: number | null;
  documentRate?: number | null;
}

export type QualityIssueStatus = 'open' | 'rectifying' | 'pending_review' | 'closed' | 'reopened' | string;

export interface QualityIssue {
  id: string;
  title: string;
  description?: string;
  detail?: string;
  category?: string;
  metricKey?: string;
  assignee?: string;
  dueDate?: string;
  status?: QualityIssueStatus;
  createdBy?: string;
  createdAt?: string;
  rectifyNote?: string;
  rectifiedBy?: string;
  rectifiedAt?: string;
  reviewComment?: string;
  reviewedBy?: string;
  reviewedAt?: string;
  [key: string]: unknown;
}

export interface ConsultMessage {
  id: string;
  operId?: string;
  patientName?: string;
  patientNameMasked?: string;
  content?: string;
  message?: string;
  question?: string;
  status?: string;
  createdAt?: string;
  reply?: string;
  repliedBy?: string;
  repliedAt?: string;
  transferStatus?: 'none' | 'transferred' | 'resolved' | string;
  transferNote?: string;
  transferredBy?: string;
  transferredAt?: string;
  transferResolvedBy?: string;
  transferResolvedAt?: string;
  transferResolveNote?: string;
  [key: string]: unknown;
}

export interface SummaryDraftSource {
  label: string;
  value?: string;
  /** 来源定位：如 documents/checks/questionnaire/basic，供详情页滚动定位。 */
  locator?: string;
  target?: string;
}

export interface RealtimeEvent {
  type?: string;
  title?: string;
  content?: string;
  time?: string;
  operId?: string;
  [key: string]: unknown;
}

export interface StaffEventsData {
  serverTime?: string;
  pendingCount?: number;
  events?: RealtimeEvent[];
}

export interface KnowledgeEntry {
  id: string;
  title: string;
  body?: string;
  snippet?: string;
  stage?: string;
  source?: string;
  version?: string;
  updatedAt?: string;
  createdAt?: string;
  createdBy?: string;
  /** pending 待审核 / reviewed 已审核 / returned 已退回（兼容 approved 等） */
  status?: string;
  reviewed?: boolean;
  /** 系统种子条目只读，不可审核修改 */
  seed?: boolean;
  readonly?: boolean;
  reviewComment?: string;
  reviewedBy?: string;
  reviewedAt?: string;
  [key: string]: unknown;
}

export interface SummaryDraftGenerated {
  draft: string;
  aiDraft?: string;
  aiMode?: string;
  aiModel?: string;
  sources?: SummaryDraftSource[];
  generatedAt?: string;
  disclaimer?: string;
}

export interface SummaryDraftSaved {
  content?: string;
  aiDraft?: string;
  aiMode?: string;
  aiModel?: string;
  savedBy?: string;
  savedAt?: string;
  status?: string;
  reviewStatus?: string;
  reviewComment?: string;
  reviewedBy?: string;
  reviewedAt?: string;
}

export interface KnowledgeItem {
  id: string;
  title: string;
  snippet?: string;
  stage?: string;
  source?: string;
  version?: string;
  updatedAt?: string;
  reviewed?: boolean;
  score?: number;
}

export interface NotificationItem {
  id: string;
  title: string;
  body: string;
  level: string;
  levelLabel?: string;
  time: string;
  source?: string;
  status?: string;
  operId?: string;
  assignee?: string;
  processedBy?: string;
  processedAt?: string;
  claimedBy?: string;
  claimedAt?: string;
  transferredFrom?: string;
  dueAt?: string;
  overdue?: boolean;
}

export interface CompletenessItem {
  key: string;
  label: string;
  status?: string;
  detail?: string;
}

export interface CompletenessData {
  items?: CompletenessItem[];
  okCount?: number;
  total?: number;
  missing?: string[] | CompletenessItem[];
}

export interface QuestionnaireAnswer {
  key?: string;
  label?: string;
  value?: string | number | boolean | null;
}

export interface PreopQuestionnaire {
  status?: string;
  comment?: string;
  reviewComment?: string;
  submittedAt?: string;
  reviewedBy?: string;
  reviewedAt?: string;
  answers?: QuestionnaireAnswer[] | Record<string, unknown>;
  items?: QuestionnaireAnswer[];
  [key: string]: unknown;
}

export interface PrepPublishItem {
  title: string;
  detail?: string;
}

export interface PrepPublishVersion {
  version?: number;
  publishedBy?: string;
  publishedAt?: string;
  items?: PrepPublishItem[];
  patientAckStatus?: 'pending' | 'acknowledged' | string;
  patientAckAt?: string | null;
  unreadCount?: number;
}

export interface PrepPublishData {
  items?: PrepPublishItem[];
  publishedBy?: string;
  publishedAt?: string;
  patientAckAt?: string | null;
  status?: string;
  version?: number;
  current?: PrepPublishVersion | null;
  history?: PrepPublishVersion[];
  historyTotal?: number;
}

export type VisitStatus = 'pending' | 'done';
export type VisitFilter = 'all' | VisitStatus;

export interface VisitSurvey {
  pain?: string | number;
  nausea?: string;
  activity?: string;
  sleep?: string;
  note?: string;
}

export interface VisitItem {
  operId: string;
  patientName?: string;
  age?: string | number;
  sex?: string;
  surgeryName?: string;
  roomName?: string;
  planTime?: string;
  phaseLabel?: string;
  surveySubmitted?: boolean;
  surveyAt?: string;
  survey?: VisitSurvey | null;
  visitStatus?: VisitStatus | string;
  assignee?: string;
  visitNote?: string;
  visitedAt?: string;
  visitedBy?: string;
}

export interface VisitsData {
  list: VisitItem[];
  pendingCount?: number;
  surveyPendingCount?: number;
}

export type HandoverBox = 'in' | 'out' | 'all';
export type HandoverPriority = 'normal' | 'high';

export interface HandoverItem {
  operId?: string;
  title: string;
  detail?: string;
  priority?: HandoverPriority | string;
  confirmedBy?: string;
  confirmedAt?: string;
}

export interface Handover {
  id: string;
  fromStaff?: string;
  toStaff?: string;
  toStaffId?: string;
  shiftDate?: string;
  items?: HandoverItem[];
  note?: string;
  status?: string;
  createdAt?: string;
  confirmedBy?: string;
  confirmedAt?: string;
}

export interface HandoversData {
  list: Handover[];
  pendingInCount?: number;
}

export interface CreateHandoverReq {
  toStaff: string;
  toStaffId?: string;
  shiftDate?: string;
  note?: string;
  items: HandoverItem[];
}

export interface CheckItem {
  item: string;
  checked: boolean;
  staffName?: string;
  updatedAt?: string;
  stage?: string;
  role?: string;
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
    operId?: string;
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

/** 医护 AI 草稿公共字段：mode=llm（AI生成）| template（模板生成），草稿须人工确认。 */
export interface AiDraftBase {
  mode?: string;
  model?: string;
  draftText?: string;
  note?: string;
  [key: string]: unknown;
}

export interface AiChecklistItem {
  key?: string;
  label?: string;
  detail?: string;
  status?: string;
  source?: string;
  [key: string]: unknown;
}

export interface AiPreopChecklistData extends AiDraftBase {
  /** 后端规范化后的 operId（可能与路由参数别名不同）。 */
  operId?: string;
  title?: string;
  items?: AiChecklistItem[];
}

export interface AiHandoverDraftData extends AiDraftBase {
  shift?: string | null;
  counts?: Record<string, unknown> | { key?: string; label?: string; value?: unknown; count?: unknown }[];
}

export interface AiConsultReplyDraftData extends AiDraftBase {
  messageId?: string;
  questionSummary?: string;
  category?: string;
  status?: string;
  transferStatus?: string;
}

export interface AiQualityFinding {
  label?: string;
  value?: unknown;
  comment?: string;
  [key: string]: unknown;
}

export interface AiQualityAnalysisData extends AiDraftBase {
  days?: number;
  findings?: AiQualityFinding[];
  suggestions?: (string | Record<string, unknown>)[];
}

export interface AiVisitEntry {
  label?: string;
  value?: unknown;
  [key: string]: unknown;
}

export interface AiVisitStructureData extends AiDraftBase {
  /** 后端规范化后的 operId，跨页填入访视记录须以此匹配列表。 */
  operId?: string;
  entries?: AiVisitEntry[];
}

export interface AiScheduleIssue {
  type?: string;
  roomName?: string;
  detail?: string;
  [key: string]: unknown;
}

export interface AiScheduleExplainData extends AiDraftBase {
  date?: string;
  issues?: AiScheduleIssue[];
}

export interface StructuredDoc {
  type: string;
  operId: string;
  found: boolean;
  title: string;
  source?: string;
  updatedAt?: string | null;
  updatedAtField?: string | null;
  createdAt?: string | null;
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
    return this.http.get<ApiResponse<PatientDetail>>(`/api/staff/patients/${encodeURIComponent(operId)}`);
  }

  document(operId: string, type: string): Observable<ApiResponse<StructuredDoc>> {
    return this.http.get<ApiResponse<StructuredDoc>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/documents/${encodeURIComponent(type)}`
    );
  }

  stats(days?: StatsDays): Observable<ApiResponse<StatsData>> {
    return this.http.get<ApiResponse<StatsData>>('/api/staff/stats', {
      params: days ? { days } : {},
    });
  }

  /** A03 今日工作事项汇总（模板生成，仅辅助导航）。 */
  workSummary(): Observable<ApiResponse<WorkSummaryData>> {
    return this.http.get<ApiResponse<WorkSummaryData>>('/api/staff/work-summary');
  }

  /** A04 自然语言统计：固定指标映射，不执行任意查询。 */
  statsQuery(question: string): Observable<ApiResponse<StatsQueryData>> {
    return this.http.post<ApiResponse<StatsQueryData>>('/api/staff/stats/query', { question });
  }

  /** 生成摘要草稿（确定性拼装，需医护审核后使用）。 */
  generateSummaryDraft(operId: string): Observable<ApiResponse<SummaryDraftGenerated>> {
    return this.http.post<ApiResponse<SummaryDraftGenerated>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/summary-draft`,
      {}
    );
  }

  /** 读取已保存的摘要草稿；未保存时 content 为空。 */
  summaryDraft(operId: string): Observable<ApiResponse<SummaryDraftSaved>> {
    return this.http.get<ApiResponse<SummaryDraftSaved>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/summary-draft`
    );
  }

  saveSummaryDraft(
    operId: string,
    content: string
  ): Observable<ApiResponse<{ ok: boolean } & SummaryDraftSaved>> {
    return this.http.post<ApiResponse<{ ok: boolean } & SummaryDraftSaved>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/summary-draft/save`,
      { content }
    );
  }

  /** 实时事件增量轮询：since 为上次 serverTime，首次不传只建立基线。 */
  events(since?: string): Observable<ApiResponse<StaffEventsData>> {
    return this.http.get<ApiResponse<StaffEventsData>>('/api/staff/events', {
      params: since ? { since } : {},
    });
  }

  knowledgeEntries(status?: string): Observable<ApiResponse<{ list: KnowledgeEntry[] }>> {
    return this.http.get<ApiResponse<{ list: KnowledgeEntry[] }>>(
      '/api/staff/knowledge/entries',
      { params: status && status !== 'all' ? { status } : {} }
    );
  }

  createKnowledgeEntry(req: {
    title: string;
    body: string;
    stage?: string;
    source?: string;
  }): Observable<ApiResponse<KnowledgeEntry>> {
    return this.http.post<ApiResponse<KnowledgeEntry>>('/api/staff/knowledge/entries', withIdem(req));
  }

  reviewKnowledgeEntry(
    id: string,
    result: 'approved' | 'returned',
    comment?: string
  ): Observable<ApiResponse<{ ok: boolean } & Partial<KnowledgeEntry>>> {
    return this.http.post<ApiResponse<{ ok: boolean } & Partial<KnowledgeEntry>>>(
      `/api/staff/knowledge/entries/${encodeURIComponent(id)}/review`,
      comment ? { result, comment } : { result }
    );
  }

  knowledgeSearch(q: string): Observable<ApiResponse<{ list: KnowledgeItem[] }>> {
    return this.http.get<ApiResponse<{ list: KnowledgeItem[] }>>(
      '/api/staff/knowledge/search',
      { params: { q } }
    );
  }

  emergency(): Observable<ApiResponse<{ list: ScheduleRow[]; total: number }>> {
    return this.http.get<ApiResponse<{ list: ScheduleRow[]; total: number }>>('/api/staff/emergency');
  }

  myCases(): Observable<ApiResponse<{ list: ScheduleRow[]; total: number; staffName: string }>> {
    return this.http.get<ApiResponse<{ list: ScheduleRow[]; total: number; staffName: string }>>(
      '/api/staff/my-cases'
    );
  }

  notifications(): Observable<ApiResponse<{ list: NotificationItem[]; pendingCount?: number }>> {
    return this.http.get<ApiResponse<{ list: NotificationItem[]; pendingCount?: number }>>(
      '/api/staff/notifications'
    );
  }

  processNotification(id: string): Observable<ApiResponse<{ ok: boolean; status?: string }>> {
    return this.http.post<ApiResponse<{ ok: boolean; status?: string }>>(
      `/api/staff/notifications/${encodeURIComponent(id)}/process`,
      {}
    );
  }

  claimNotification(
    id: string
  ): Observable<ApiResponse<{ ok: boolean; status?: string; claimedBy?: string; claimedAt?: string }>> {
    return this.http.post<
      ApiResponse<{ ok: boolean; status?: string; claimedBy?: string; claimedAt?: string }>
    >(`/api/staff/notifications/${encodeURIComponent(id)}/claim`, {});
  }

  transferNotification(
    id: string,
    toStaff: string
  ): Observable<ApiResponse<{ ok: boolean; status?: string; assignee?: string; transferredFrom?: string }>> {
    return this.http.post<
      ApiResponse<{ ok: boolean; status?: string; assignee?: string; transferredFrom?: string }>
    >(`/api/staff/notifications/${encodeURIComponent(id)}/transfer`, { toStaff });
  }

  completeness(operId: string): Observable<ApiResponse<CompletenessData>> {
    return this.http.get<ApiResponse<CompletenessData>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/completeness`
    );
  }

  preopQuestionnaire(operId: string): Observable<ApiResponse<PreopQuestionnaire>> {
    return this.http.get<ApiResponse<PreopQuestionnaire>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/preop-questionnaire`
    );
  }

  reviewPreopQuestionnaire(
    operId: string,
    status: string,
    comment: string
  ): Observable<ApiResponse<{ ok: boolean } & PreopQuestionnaire>> {
    return this.http.post<ApiResponse<{ ok: boolean } & PreopQuestionnaire>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/preop-questionnaire/review`,
      { status, comment }
    );
  }

  prepPublish(operId: string): Observable<ApiResponse<PrepPublishData>> {
    return this.http.get<ApiResponse<PrepPublishData>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/prep-publish`
    );
  }

  publishPrep(
    operId: string,
    items: PrepPublishItem[]
  ): Observable<ApiResponse<{ ok: boolean } & PrepPublishData>> {
    return this.http.post<ApiResponse<{ ok: boolean } & PrepPublishData>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/prep-publish`,
      withIdem({ items })
    );
  }

  visits(status: VisitFilter = 'all'): Observable<ApiResponse<VisitsData>> {
    return this.http.get<ApiResponse<VisitsData>>('/api/staff/visits', {
      params: { status },
    });
  }

  assignVisit(
    operId: string,
    assignee?: string
  ): Observable<ApiResponse<{ ok: boolean; assignee?: string }>> {
    return this.http.post<ApiResponse<{ ok: boolean; assignee?: string }>>(
      `/api/staff/visits/${encodeURIComponent(operId)}/assign`,
      assignee ? { assignee } : {}
    );
  }

  recordVisit(
    operId: string,
    note: string,
    status: VisitStatus
  ): Observable<ApiResponse<{ ok: boolean; visitStatus?: VisitStatus }>> {
    return this.http.post<ApiResponse<{ ok: boolean; visitStatus?: VisitStatus }>>(
      `/api/staff/visits/${encodeURIComponent(operId)}/record`,
      { note, status }
    );
  }

  handovers(box: HandoverBox = 'in'): Observable<ApiResponse<HandoversData>> {
    return this.http.get<ApiResponse<HandoversData>>('/api/staff/handovers', {
      params: { box },
    });
  }

  createHandover(
    req: CreateHandoverReq
  ): Observable<ApiResponse<{ id: string; status?: string; createdAt?: string }>> {
    return this.http.post<ApiResponse<{ id: string; status?: string; createdAt?: string }>>(
      '/api/staff/handovers',
      withIdem(req)
    );
  }

  confirmHandover(
    id: string
  ): Observable<ApiResponse<{ ok: boolean; status?: string; confirmedAt?: string }>> {
    return this.http.post<ApiResponse<{ ok: boolean; status?: string; confirmedAt?: string }>>(
      `/api/staff/handovers/${encodeURIComponent(id)}/confirm`,
      {}
    );
  }


  qualityIssues(status?: string): Observable<ApiResponse<{ list: QualityIssue[]; total?: number }>> {
    return this.http.get<ApiResponse<{ list: QualityIssue[]; total?: number }>>(
      '/api/staff/quality-issues',
      { params: status && status !== 'all' ? { status } : {} }
    );
  }

  createQualityIssue(req: {
    title: string;
    assignee: string;
    metricKey?: string;
    detail?: string;
    dueDate?: string;
  }): Observable<ApiResponse<QualityIssue>> {
    return this.http.post<ApiResponse<QualityIssue>>('/api/staff/quality-issues', withIdem(req));
  }

  rectifyQualityIssue(
    id: string,
    note: string
  ): Observable<ApiResponse<{ ok: boolean } & Partial<QualityIssue>>> {
    return this.http.post<ApiResponse<{ ok: boolean } & Partial<QualityIssue>>>(
      `/api/staff/quality-issues/${encodeURIComponent(id)}/rectify`,
      { note }
    );
  }

  reviewQualityIssue(
    id: string,
    result: 'closed' | 'reopen',
    comment: string
  ): Observable<ApiResponse<{ ok: boolean } & Partial<QualityIssue>>> {
    return this.http.post<ApiResponse<{ ok: boolean } & Partial<QualityIssue>>>(
      `/api/staff/quality-issues/${encodeURIComponent(id)}/review`,
      { result, comment }
    );
  }

  consultMessages(status?: string): Observable<ApiResponse<{ list: ConsultMessage[]; total?: number; pendingCount?: number; transferredCount?: number }>> {
    return this.http.get<ApiResponse<{ list: ConsultMessage[]; total?: number; pendingCount?: number; transferredCount?: number }>>(
      '/api/staff/consult-messages',
      { params: status && status !== 'all' ? { status } : {} }
    );
  }

  replyConsultMessage(
    id: string,
    reply: string
  ): Observable<ApiResponse<{ ok: boolean } & Partial<ConsultMessage>>> {
    return this.http.post<ApiResponse<{ ok: boolean } & Partial<ConsultMessage>>>(
      `/api/staff/consult-messages/${encodeURIComponent(id)}/reply`,
      { reply }
    );
  }

  transferConsultMessage(
    id: string,
    note?: string
  ): Observable<ApiResponse<{ ok: boolean } & Partial<ConsultMessage>>> {
    return this.http.post<ApiResponse<{ ok: boolean } & Partial<ConsultMessage>>>(
      `/api/staff/consult-messages/${encodeURIComponent(id)}/transfer`,
      note ? { note } : {}
    );
  }

  resolveConsultMessage(
    id: string,
    note?: string
  ): Observable<ApiResponse<{ ok: boolean } & Partial<ConsultMessage>>> {
    return this.http.post<ApiResponse<{ ok: boolean } & Partial<ConsultMessage>>>(
      `/api/staff/consult-messages/${encodeURIComponent(id)}/resolve`,
      note ? { note } : {}
    );
  }

  batchAssignVisits(
    operIds: string[],
    assignee?: string
  ): Observable<ApiResponse<{ ok: boolean; assignee?: string; updated?: number; count?: number }>> {
    return this.http.post<
      ApiResponse<{ ok: boolean; assignee?: string; updated?: number; count?: number }>
    >('/api/staff/visits/batch-assign', assignee ? { operIds, assignee } : { operIds });
  }

  reviewSummaryDraft(
    operId: string,
    result: 'approved' | 'returned',
    comment: string
  ): Observable<ApiResponse<{ ok: boolean } & SummaryDraftSaved>> {
    return this.http.post<ApiResponse<{ ok: boolean } & SummaryDraftSaved>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/summary-draft/review`,
      { result, comment }
    );
  }

  confirmHandoverItem(
    id: string,
    index: number
  ): Observable<ApiResponse<{ ok: boolean; status?: string; confirmedBy?: string; confirmedAt?: string }>> {
    return this.http.post<
      ApiResponse<{ ok: boolean; status?: string; confirmedBy?: string; confirmedAt?: string }>
    >(`/api/staff/handovers/${encodeURIComponent(id)}/items/${index}/confirm`, {});
  }

  listChecks(operId: string): Observable<ApiResponse<{ list: CheckItem[] }>> {
    return this.http.get<ApiResponse<{ list: CheckItem[] }>>(
      `/api/staff/patients/${encodeURIComponent(operId)}/checks`
    );
  }

  saveCheck(operId: string, item: string, checked: boolean): Observable<ApiResponse<{ ok: boolean } & Partial<CheckItem>>> {
    return this.http.post<ApiResponse<{ ok: boolean } & Partial<CheckItem>>>(`/api/staff/patients/${encodeURIComponent(operId)}/checks`, {
      item,
      checked,
    });
  }

  // ---- 医护 AI 草稿（仅生成草稿供人工确认，不自动发送/保存） ----

  /** 术前核查要点生成：逐项清单 + 草稿文本。 */
  aiPreopChecklist(operId: string): Observable<ApiResponse<AiPreopChecklistData>> {
    return this.http.post<ApiResponse<AiPreopChecklistData>>('/api/staff/ai/preop-checklist', { operId });
  }

  /** 交接草稿生成：填入交接创建表单后人工编辑发出。 */
  aiHandoverDraft(shift?: string): Observable<ApiResponse<AiHandoverDraftData>> {
    return this.http.post<ApiResponse<AiHandoverDraftData>>(
      '/api/staff/ai/handover-draft',
      shift ? { shift } : {}
    );
  }

  /** 咨询回复草稿：填入回复框，人工编辑后手动发送。 */
  aiConsultReplyDraft(id: string): Observable<ApiResponse<AiConsultReplyDraftData>> {
    return this.http.post<ApiResponse<AiConsultReplyDraftData>>(
      `/api/staff/consult-messages/${encodeURIComponent(id)}/ai-reply-draft`,
      {}
    );
  }

  /** 质控分析草稿：findings + suggestions + 草稿文本，可复制。 */
  aiQualityAnalysis(days: number): Observable<ApiResponse<AiQualityAnalysisData>> {
    return this.http.post<ApiResponse<AiQualityAnalysisData>>('/api/staff/ai/quality-analysis', { days });
  }

  /** 访视记录整理：自由文本 -> 结构化条目 + 草稿文本。 */
  aiVisitStructure(operId: string, text: string): Observable<ApiResponse<AiVisitStructureData>> {
    return this.http.post<ApiResponse<AiVisitStructureData>>('/api/staff/ai/visit-structure', {
      operId,
      text,
    });
  }

  /** 排班冲突解释：issues 列表 + 草稿文本。 */
  aiScheduleExplain(date?: string): Observable<ApiResponse<AiScheduleExplainData>> {
    return this.http.post<ApiResponse<AiScheduleExplainData>>(
      '/api/staff/ai/schedule-explain',
      date ? { date } : {}
    );
  }
}
