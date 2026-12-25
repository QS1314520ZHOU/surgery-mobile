import { Component, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { FmtDatePipe, PainScorePipe } from '../../core/format.pipe';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService, SurgerySummary, RehabDiaryEntry } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-rehab-diary',imports:[IconComponent,FmtDatePipe, PainScorePipe,FormsModule,RouterLink,BottomNavComponent],
templateUrl:'./rehab-diary.page.html',styleUrl:'./rehab-diary.page.scss'})
export class RehabDiaryPage implements OnInit {
  private api=inject(ApiService);
  surgeries:SurgerySummary[]=[]; operId='';
  pain=2; activity='可自主活动'; note='';
  entries:RehabDiaryEntry[]=[];
  loading=true; loadError=''; historyError=''; historyLoading=true;
  submitting=false; error=''; submitted=false;
  private pageCache=inject(PageCacheService);
  private loadSeq=0; private historySeq=0;

  ngOnInit(){
    const cached=this.pageCache.get<{surgeries:SurgerySummary[];operId:string;entries:RehabDiaryEntry[]}>('rehab-diary');
    if(cached){ this.surgeries=cached.surgeries||[]; this.operId=cached.operId||''; this.entries=cached.entries||[]; }
    this.load();
  }
  private saveCache(){
    this.pageCache.set('rehab-diary',{surgeries:this.surgeries,operId:this.operId,entries:this.entries});
  }
  load(){
    if(!this.surgeries.length) this.loading=true;
    this.loadError='';
    const seq=++this.loadSeq;
    this.api.surgeries().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false;
        if(res.code!==0){ this.loadError=res.message||'加载失败'; return; }
        this.surgeries=res.data||[];
        if(!this.surgeries.some(s=>s.operId===this.operId)){
          const postOp=this.surgeries.find(s=>this.isPostOp(s));
          this.operId=(postOp??this.surgeries[0])?.operId||'';
        }
        this.saveCache();
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.loadError=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
    this.loadHistory();
  }
  private isPostOp(s:SurgerySummary){
    const phase=(s.phase||'').toLowerCase();
    return ['done','completed','complete','postop','post_op','finished'].includes(phase)
      || ['已完成','术后','手术结束','返回病房'].some(k=>(s.scheduleFlag||'').includes(k)||(s.phaseLabel||'').includes(k));
  }
  loadHistory(){
    this.historyError='';
    if(!this.entries.length) this.historyLoading=true;
    const seq=++this.historySeq;
    this.api.rehabDiary().subscribe({
      next:res=>{
        if(seq!==this.historySeq) return;
        this.historyLoading=false;
        if(res.code!==0){ this.historyError=res.message||'日记加载失败'; return; }
        const data=res.data as {list:RehabDiaryEntry[]}|RehabDiaryEntry[];
        this.entries=Array.isArray(data)?data:(data?.list||[]);
        this.saveCache();
      },
      error:err=>{ if(seq!==this.historySeq) return; this.historyLoading=false; this.historyError=err?.error?.message||'日记加载失败'; }
    });
  }
  surgeryName(e:RehabDiaryEntry){
    return e.operName||e.surgeryName
      ||this.surgeries.find(s=>s.operId===e.operId)?.operName||'术后康复';
  }
  submit(){
    if(this.submitting||!this.operId) return;
    this.error=''; this.submitted=false;
    if(this.note.trim().length>1000){ this.error='备注不能超过 1000 字'; return; }
    this.submitting=true;
    this.api.submitRehabDiary({operId:this.operId,pain:this.pain,activity:this.activity,note:this.note}).subscribe({
      next:res=>{
        this.submitting=false;
        if(res.code===0){ this.submitted=true; this.note=''; this.loadHistory(); }
        else this.error=res.message||'保存失败，请重试';
      },
      error:err=>{ this.submitting=false; this.error=err?.error?.message||'保存失败，请重试'; }
    });
  }
}
