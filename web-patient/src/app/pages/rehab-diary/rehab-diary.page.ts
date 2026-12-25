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
  private idemKey=''; private idemSig='';
  private historyOperId=''; // 已请求历史的 operId，避免 surgeries 返回后对同一台重复请求
  private entriesOperId=''; // 当前 entries 所属 operId，换台时清掉避免串台显示

  ngOnInit(){
    const cached=this.pageCache.get<{surgeries:SurgerySummary[];operId:string;entries:RehabDiaryEntry[]}>('rehab-diary');
    if(cached){ this.surgeries=cached.surgeries||[]; this.operId=cached.operId||''; this.entries=cached.entries||[];
      this.entriesOperId=this.entries.length?this.operId:''; }
    this.load();
  }
  private saveCache(){
    this.pageCache.set('rehab-diary',{surgeries:this.surgeries,operId:this.operId,entries:this.entries});
  }
  load(){
    if(!this.surgeries.length) this.loading=true;
    this.loadError='';
    const seq=++this.loadSeq;
    // 已有 operId（缓存）可并行拉历史；没有则等 surgeries 返回定 operId 后再拉，
    // 后端 GET /rehab-diary 的 operId 必填，无参必 400
    if(this.operId) this.loadHistory();
    this.api.surgeries().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false;
        if(res.code!==0){ this.loadError=res.message||'加载失败';
          if(!this.operId) this.historyLoading=false; return; }
        this.surgeries=res.data||[];
        if(!this.surgeries.some(s=>s.operId===this.operId)){
          const postOp=this.surgeries.find(s=>this.isPostOp(s));
          this.operId=(postOp??this.surgeries[0])?.operId||'';
        }
        if(!this.operId){
          // 无手术：不调日记接口，显空状态，并清掉可能残留的缓存日记
          this.entries=[]; this.entriesOperId=''; this.historyOperId='';
          this.historyLoading=false; this.historyError='';
        } else if(this.operId!==this.historyOperId){
          this.loadHistory();
        }
        this.saveCache();
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false;
        this.loadError=err?.error?.message||'加载失败，请检查网络后重试';
        if(!this.operId) this.historyLoading=false; }
    });
  }
  private isPostOp(s:SurgerySummary){
    const phase=(s.phase||'').toLowerCase();
    // 与后端 ProgressService.isPostopPhase 一致：done/outRoom/anesEnd/operEnd
    // （phase 已小写化，故用小写形；anesEnd 标签「复苏中」也须算术后）。
    return ['done','outroom','anesend','operend','completed','complete','postop','post_op','finished'].includes(phase)
      || ['已完成','术后','手术结束','返回病房','复苏中'].some(k=>(s.scheduleFlag||'').includes(k)||(s.phaseLabel||'').includes(k));
  }
  loadHistory(){
    if(!this.operId){ this.historyLoading=false; return; } // 无手术不调接口（operId 必填）
    const operId=this.operId;
    this.historyOperId=operId;
    if(this.entriesOperId && this.entriesOperId!==operId){ this.entries=[]; this.entriesOperId=''; }
    this.historyError='';
    if(!this.entries.length) this.historyLoading=true;
    const seq=++this.historySeq;
    this.api.rehabDiary(operId).subscribe({
      next:res=>{
        if(seq!==this.historySeq || operId!==this.operId) return;
        this.historyLoading=false;
        if(res.code!==0){ this.historyError=res.message||'日记加载失败'; this.historyOperId=''; return; }
        const data=res.data as {list:RehabDiaryEntry[]}|RehabDiaryEntry[];
        this.entries=Array.isArray(data)?data:(data?.list||[]);
        this.entriesOperId=operId;
        this.saveCache();
      },
      error:err=>{ if(seq!==this.historySeq || operId!==this.operId) return;
        this.historyLoading=false; this.historyError=err?.error?.message||'日记加载失败'; this.historyOperId=''; }
    });
  }
  onOperIdChange(){ this.saveCache(); this.loadHistory(); }
  surgeryName(e:RehabDiaryEntry){
    return e.operName||e.surgeryName
      ||this.surgeries.find(s=>s.operId===e.operId)?.operName||'术后康复';
  }
  submit(){
    if(this.submitting||!this.operId) return;
    this.error=''; this.submitted=false;
    if(this.note.trim().length>1000){ this.error='备注不能超过 1000 字'; return; }
    this.submitting=true;
    const entry={operId:this.operId,pain:this.pain,activity:this.activity,note:this.note};
    const sig=JSON.stringify(entry);
    if(sig!==this.idemSig){ this.idemSig=sig;
      this.idemKey=globalThis.crypto?.randomUUID ? globalThis.crypto.randomUUID()
        : 'rd-'+Date.now()+'-'+Math.random().toString(36).slice(2,12); }
    this.api.submitRehabDiary(entry,this.idemKey).subscribe({
      next:res=>{
        this.submitting=false;
        if(res.code===0){ this.submitted=true; this.note=''; this.idemKey=''; this.idemSig=''; this.loadHistory(); }
        else this.error=res.message||'保存失败，请重试';
      },
      error:err=>{ this.submitting=false; this.error=err?.error?.message||'保存失败，请重试'; }
    });
  }
}
