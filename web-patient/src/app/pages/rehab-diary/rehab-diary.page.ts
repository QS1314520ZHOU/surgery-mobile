import { Component, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService, SurgerySummary, RehabDiaryEntry } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({selector:'app-rehab-diary',imports:[IconComponent,DatePipe,FormsModule,RouterLink,BottomNavComponent],
templateUrl:'./rehab-diary.page.html',styleUrl:'./rehab-diary.page.scss'})
export class RehabDiaryPage implements OnInit {
  private api=inject(ApiService);
  surgeries:SurgerySummary[]=[]; operId='';
  pain=2; activity='可自主活动'; note='';
  entries:RehabDiaryEntry[]=[];
  loading=true; loadError=''; historyError=''; historyLoading=true;
  submitting=false; error=''; submitted=false;

  ngOnInit(){ this.load(); }
  load(){
    this.loading=true; this.loadError='';
    this.api.surgeries().subscribe({
      next:res=>{
        this.loading=false;
        if(res.code!==0){ this.loadError=res.message||'加载失败'; return; }
        this.surgeries=res.data||[];
        const postOp=this.surgeries.find(s=>this.isPostOp(s));
        this.operId=(postOp??this.surgeries[0])?.operId||'';
      },
      error:err=>{ this.loading=false; this.loadError=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
    this.loadHistory();
  }
  private isPostOp(s:SurgerySummary){
    const phase=(s.phase||'').toLowerCase();
    return ['done','completed','complete','postop','post_op','finished'].includes(phase)
      || ['已完成','术后','手术结束','返回病房'].some(k=>(s.scheduleFlag||'').includes(k)||(s.phaseLabel||'').includes(k));
  }
  loadHistory(){
    this.historyError=''; this.historyLoading=true;
    this.api.rehabDiary().subscribe({
      next:res=>{
        this.historyLoading=false;
        if(res.code!==0){ this.historyError=res.message||'日记加载失败'; return; }
        const data=res.data as {list:RehabDiaryEntry[]}|RehabDiaryEntry[];
        this.entries=Array.isArray(data)?data:(data?.list||[]);
      },
      error:err=>{ this.historyLoading=false; this.historyError=err?.error?.message||'日记加载失败'; }
    });
  }
  surgeryName(e:RehabDiaryEntry){
    return e.operName||e.surgeryName
      ||this.surgeries.find(s=>s.operId===e.operId)?.operName||'术后康复';
  }
  submit(){
    if(this.submitting||!this.operId) return;
    this.error=''; this.submitted=false; this.submitting=true;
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
