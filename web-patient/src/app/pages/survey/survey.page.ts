import { Component, OnInit, inject } from '@angular/core';
import { FmtDatePipe, PainScorePipe, BadgeCountPipe } from '../../core/format.pipe';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService, SurgerySummary, SurveyHistory, SurveyTask } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-survey',imports:[FmtDatePipe, PainScorePipe, BadgeCountPipe,FormsModule,RouterLink,BottomNavComponent,IconComponent],
templateUrl:'./survey.page.html',styleUrl:'./survey.page.scss'})
export class SurveyPage implements OnInit {
  private api=inject(ApiService);
  surgeries:SurgerySummary[]=[]; eligible:SurgerySummary[]=[]; operId='';
  painScore=2; nausea='无'; mobility='可自主活动'; sleep='尚可'; comment='';
  submitted=false; submitting=false; error=''; confirmSubmit=false;
  private pageCache=inject(PageCacheService);
  private loadSeq=0; private tasksSeq=0; private historySeq=0;
  loading=true; loadError=''; history:SurveyHistory[]=[]; historyError=''; historyLoading=true;
  tasks:SurveyTask[]=[];
  private idempotencyKey=this.newKey();

  ngOnInit(){
    const cached=this.pageCache.get<{surgeries:SurgerySummary[];eligible:SurgerySummary[];operId:string;tasks:SurveyTask[];history:SurveyHistory[]}>('survey');
    if(cached){
      this.surgeries=cached.surgeries||[]; this.eligible=cached.eligible||[];
      this.operId=cached.operId||''; this.tasks=cached.tasks||[]; this.history=cached.history||[];
    }
    this.load();
  }
  private saveCache(){
    this.pageCache.set('survey',{surgeries:this.surgeries,eligible:this.eligible,operId:this.operId,tasks:this.tasks,history:this.history});
  }
  load(){
    if(!this.eligible.length) this.loading=true;
    this.loadError='';
    const seq=++this.loadSeq;
    this.api.surgeries().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false;
        if(res.code!==0){ this.loadError=res.message||'加载失败'; return; }
        this.surgeries=res.data||[];
        this.eligible=this.surgeries.filter(s=>this.isPostOp(s));
        if(!this.eligible.some(s=>s.operId===this.operId)) this.operId=this.eligible[0]?.operId||'';
        this.applyPendingTask();
        this.saveCache();
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.loadError=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
    this.loadTasks();
    this.loadHistory();
  }
  loadTasks(){
    // 任务接口失败不阻断填表：静默保留现有逻辑。
    const seq=++this.tasksSeq;
    this.api.surveyTasks().subscribe({
      next:res=>{ if(seq!==this.tasksSeq) return; if(res.code===0){ this.tasks=res.data?.list||[]; this.applyPendingTask(); this.saveCache(); } },
      error:()=>{ /* 忽略 */ }
    });
  }
  private applyPendingTask(){
    const pending=this.tasks.find(t=>t.status==='pending');
    if(!pending) return;
    const match=this.surgeries.find(s=>s.operId===pending.operId);
    if(match && !this.eligible.some(s=>s.operId===match.operId)) this.eligible=[match,...this.eligible];
    if(match) this.operId=pending.operId;
  }
  taskFor(operId:string){ return this.tasks.find(t=>t.operId===operId); }
  get currentTask(){ return this.taskFor(this.operId); }
  get pendingCount(){ return this.tasks.filter(t=>t.status==='pending').length; }
  private isPostOp(s:SurgerySummary){
    const phase=(s.phase||'').toLowerCase();
    return ['done','completed','complete','postop','post_op','finished'].includes(phase)
      || ['已完成','术后','手术结束','返回病房'].some(k=>(s.scheduleFlag||'').includes(k)||(s.phaseLabel||'').includes(k));
  }
  loadHistory(){
    this.historyError='';
    if(!this.history.length) this.historyLoading=true;
    const seq=++this.historySeq;
    this.api.surveys().subscribe({
      next:res=>{ if(seq!==this.historySeq) return; this.historyLoading=false;
        if(res.code===0){ this.history=res.data.list||[]; this.saveCache(); }
        else this.historyError=res.message||'历史记录加载失败'; },
      error:err=>{ if(seq!==this.historySeq) return; this.historyLoading=false; this.historyError=err?.error?.message||'历史记录加载失败'; }
    });
  }
  private newKey(){
    const c=globalThis.crypto as Crypto|undefined;
    return c?.randomUUID ? c.randomUUID() : 'survey-'+Date.now()+'-'+Math.random().toString(36).slice(2,12);
  }
  askSubmit(){
    if(this.submitting||!this.operId) return;
    this.error=''; this.confirmSubmit=true;
  }
  submit(){
    if(this.submitting||!this.operId) return;
    this.error=''; this.submitted=false; this.submitting=true;
    this.api.submitSurvey({operId:this.operId,painScore:this.painScore,nausea:this.nausea,
      mobility:this.mobility,sleep:this.sleep,comment:this.comment,idempotencyKey:this.idempotencyKey}).subscribe({
      next:res=>{
        this.submitting=false;
        if(res.code===0){ this.submitted=true; this.confirmSubmit=false; this.comment=''; this.idempotencyKey=this.newKey(); this.loadHistory(); this.loadTasks(); }
        else this.error=res.message||'提交失败，请重试';
      },
      error:err=>{ this.submitting=false; this.error=err?.error?.message||'提交失败，请重试'; }
    });
  }
}
