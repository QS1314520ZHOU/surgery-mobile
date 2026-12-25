import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { Subscription } from 'rxjs';
import { RealtimeService } from '../../core/realtime.service';
import { FmtDatePipe, FmtTextPipe, BadgeCountPipe } from '../../core/format.pipe';
import { FormsModule } from '@angular/forms';
import { ApiService, ConsultMessage, SurgerySummary } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-consult-messages',imports:[IconComponent,FmtDatePipe,FmtTextPipe, BadgeCountPipe,FormsModule,BottomNavComponent],
templateUrl:'./consult-messages.page.html',styleUrl:'./consult-messages.page.scss'})
export class ConsultMessagesPage implements OnInit, OnDestroy {
  private api=inject(ApiService);
  private realtime=inject(RealtimeService); private subs=new Subscription();
  hasNewReply=false;
  readonly maxLength=500;
  surgeries:SurgerySummary[]=[]; operId='';
  content='';
  messages:ConsultMessage[]=[];
  disclaimer='';
  loading=true; loadError='';
  submitting=false; error=''; submitted=false;
  private pageCache=inject(PageCacheService);
  private loadSeq=0;
  private idemKey=''; private idemSig='';

  ngOnInit(){
    const cached=this.pageCache.get<{surgeries:SurgerySummary[];messages:ConsultMessage[];disclaimer:string}>('consult-messages');
    if(cached){ this.surgeries=cached.surgeries||[]; this.messages=cached.messages||[]; this.disclaimer=cached.disclaimer||''; }
    this.load();
    // 医护回复等实时事件：提示有新回复并自动刷新列表。
    this.subs.add(this.realtime.events$.subscribe(events=>{
      if(events.some(e=>/consult|reply|留言/i.test(e.type||''))){
        this.hasNewReply=true; this.load(true);
      }
    }));
  }
  ngOnDestroy(){ this.subs.unsubscribe(); }

  load(silent=false){
    if(!silent) this.loading=true;
    this.loadError='';
    const seq=++this.loadSeq;
    // 关联手术可选：加载失败不阻断留言，仍可不关联手术提交。
    this.api.surgeries().subscribe({
      next:res=>{ if(seq!==this.loadSeq) return; if(res.code===0){ this.surgeries=res.data||[];
          if(this.operId && !this.surgeries.some(s=>s.operId===this.operId)) this.operId='';
          this.saveCache(); } },
      error:()=>{ /* 静默降级为不关联手术 */ }
    });
    this.api.consultMessages().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false;
        if(res.code!==0){ this.loadError=res.message||'留言加载失败'; return; }
        const data=res.data as {list:ConsultMessage[];disclaimer?:string}|ConsultMessage[];
        this.messages=Array.isArray(data)?data:(data?.list||[]);
        this.disclaimer=(!Array.isArray(data)&&data?.disclaimer)
          || this.messages.find(m=>m.disclaimer)?.disclaimer || '';
        this.saveCache();
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.loadError=err?.error?.message||'留言加载失败，请检查网络后重试'; }
    });
  }
  private saveCache(){
    this.pageCache.set('consult-messages',{surgeries:this.surgeries,messages:this.messages,disclaimer:this.disclaimer});
  }

  get pendingCount(){
    return this.messages.filter(m=>!this.isReplied(m)).length;
  }
  isReplied(m:ConsultMessage){
    return !!m.reply || ['replied','answered','closed','已回复'].includes((m.status||'').toLowerCase());
  }
  statusLabel(m:ConsultMessage){ return this.isReplied(m) ? '已回复' : '待回复'; }
  surgeryName(m:ConsultMessage){
    if(!m.operId) return '未关联手术';
    return m.operName||m.surgeryName
      ||this.surgeries.find(s=>s.operId===m.operId)?.operName||'关联手术';
  }

  submit(){
    if(this.submitting) return;
    const text=this.content.trim();
    this.error=''; this.submitted=false;
    if(!text){ this.error='请填写留言内容'; return; }
    if(text.length>this.maxLength){ this.error=`留言不能超过 ${this.maxLength} 字`; return; }
    this.submitting=true;
    const sig=(this.operId||'')+'|'+text;
    if(sig!==this.idemSig){ this.idemSig=sig;
      this.idemKey=globalThis.crypto?.randomUUID ? globalThis.crypto.randomUUID()
        : 'cm-'+Date.now()+'-'+Math.random().toString(36).slice(2,12); }
    this.api.submitConsultMessage(text,this.operId||undefined,this.idemKey).subscribe({
      next:res=>{
        this.submitting=false;
        if(res.code===0){
          this.submitted=true; this.content=''; this.idemKey=''; this.idemSig='';
          if(res.data?.content){ this.messages=[res.data,...this.messages]; this.saveCache(); }
          else this.load();
        } else this.error=res.message||'提交失败，请重试';
      },
      error:err=>{ this.submitting=false; this.error=err?.error?.message||'提交失败，请重试'; }
    });
  }
}
