import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { FmtDatePipe, FmtTextPipe, OperRoomPipe } from '../../core/format.pipe';
import { Router, RouterLink } from '@angular/router';
import { ApiService, SurgerySummary, Prep, MessageItem } from '../../core/api.service';
import { SpeechService } from '../../core/speech.service';
import { PageCacheService } from '../../core/page-cache.service';
import { UnreadService } from '../../core/unread.service';

@Component({selector:'app-home',imports:[FmtDatePipe,FmtTextPipe, OperRoomPipe,RouterLink,IconComponent,BottomNavComponent],
templateUrl:'./home.page.html',styleUrl:'./home.page.scss'})
export class HomePage implements OnInit, OnDestroy {
  private api=inject(ApiService); private router=inject(Router);
  speech=inject(SpeechService);
  private pageCache=inject(PageCacheService);
  private unreadSvc=inject(UnreadService);
  list:SurgerySummary[]=[]; prep:Prep|null=null; primary:SurgerySummary|null=null;
  loading=true; error=''; prepLoading=false; prepError='';
  checked:Record<string,boolean>={};
  unreadMessages:MessageItem[]=[];
  ackBusy=false; ackError='';
  msgAckingId=''; msgAckError='';
  private loadSeq=0; private unreadSeq=0; private prepSeq=0;

  private saveCache(){
    this.pageCache.set('home',{list:this.list,primary:this.primary,prep:this.prep,unreadMessages:this.unreadMessages});
  }

  ngOnInit(){
    // 返回首页先用旧数据渲染，后台刷新，不整页闪 loading。
    const cached=this.pageCache.get<{list:SurgerySummary[];primary:SurgerySummary|null;prep:Prep|null;unreadMessages:MessageItem[]}>('home');
    if(cached){
      this.list=cached.list||[]; this.primary=cached.primary||null;
      this.prep=cached.prep||null; this.unreadMessages=cached.unreadMessages||[];
      if(this.primary){
        try{ this.checked=JSON.parse(localStorage.getItem('prep-notes:'+this.primary.operId)||'{}'); }catch{ this.checked={}; }
      }
    }
    this.load();
  }
  ngOnDestroy(){ if(this.speech.speakingId==='prep') this.speech.stop(); }
  load(){
    if(!this.list.length) this.loading=true;
    this.error=''; this.prepError='';
    const seq=++this.loadSeq;
    this.loadUnread();
    this.api.surgeries().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false;
        if(res.code!==0){ this.error=res.message||'加载失败'; return; }
        this.list=res.data||[];
        this.primary=this.list.find(s=>s.phase!=='done'&&s.phase!=='cancelled'&&s.scheduleFlag!=='已完成')??this.list[0]??null;
        if(this.primary){
          try{ this.checked=JSON.parse(localStorage.getItem('prep-notes:'+this.primary.operId)||'{}'); }catch{ this.checked={}; }
          if(this.prep && this.prep.operId!==this.primary.operId) this.prep=null;
          this.loadPrep();
        } else this.prep=null;
        this.saveCache();
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
  loadUnread(){
    const seq=++this.unreadSeq;
    this.api.messages().subscribe({
      next:res=>{
        if(seq!==this.unreadSeq || res.code!==0) return;
        // 未读或需确认回执的重要通知都置顶展示
        this.unreadMessages=(res.data.list||[]).filter(m=>!m.read||(m.needAck&&!m.ackedAt)).slice(0,3);
        this.saveCache();
      },
      error:()=>{ /* 保留旧通知，不因刷新失败清空 */ }
    });
  }
  ackMessage(m:MessageItem){
    if(this.msgAckingId||m.ackedAt) return;
    this.msgAckingId=m.id; this.msgAckError='';
    this.api.ackMessage(m.id).subscribe({
      next:res=>{
        this.msgAckingId='';
        if(res.code===0){ const wasUnread=!m.read; m.ackedAt=res.data?.ackedAt||new Date().toISOString(); m.read=true;
          if(wasUnread) this.unreadSvc.decrement(); this.saveCache(); }
        else this.msgAckError=res.message||'确认失败，请重试';
      },
      error:err=>{ this.msgAckingId=''; this.msgAckError=err?.error?.message||'确认失败，请重试'; }
    });
  }
  speakPrep(){
    if(!this.prep) return;
    const published=(this.prep.publishedItems||[]).map(i=>i.title+'。'+(i.detail||'')).join(' ');
    this.speech.toggle('prep',this.prep.stageTitle+'。'+this.prep.stageBody+' '+published);
  }
  loadPrep(){
    if(!this.primary) return;
    const operId=this.primary.operId;
    const seq=++this.prepSeq;
    if(!this.prep) this.prepLoading=true;
    this.prepError='';
    this.api.prep(operId).subscribe({
      next:res=>{ if(seq!==this.prepSeq) return; this.prepLoading=false;
        if(res.code===0){ this.prep=res.data; this.saveCache(); }
        else if(!this.prep) this.prepError=res.message||'准备事项加载失败'; },
      error:err=>{ if(seq!==this.prepSeq) return; this.prepLoading=false;
        if(!this.prep) this.prepError=err?.error?.message||'准备事项加载失败'; }
    });
  }
  openMessage(m:MessageItem){
    const go=()=>{ if(m.operId) void this.router.navigate(['/progress',m.operId]); else void this.router.navigateByUrl('/messages'); };
    if(m.read){ go(); return; }
    this.api.markMessageRead(m.id).subscribe({next:()=>go(),error:()=>go()});
  }
  toggle(id:string){
    if(!this.primary) return;
    this.checked[id]=!this.checked[id];
    localStorage.setItem('prep-notes:'+this.primary.operId,JSON.stringify(this.checked));
  }
  /** 通用清单已确认但医护新发布版本未确认时，仍须可再次确认。 */
  get prepAckNeeded(){ return !!this.prep && (!this.prep.acknowledgedAt || this.prep.publishedAckStatus==='pending'); }
  acknowledge(){
    if(!this.primary||!this.prep||this.ackBusy||!this.prepAckNeeded) return;
    this.ackBusy=true; this.ackError='';
    this.api.ackPrep(this.primary.operId,this.prep.contentVersion,this.prep.publishedVersion).subscribe({
      next:res=>{
        this.ackBusy=false;
        if(res.code===0 && this.prep){ const at=res.data?.acknowledgedAt||new Date().toISOString();
          this.prep={...this.prep,acknowledgedAt:this.prep.acknowledgedAt||at,
            publishedAckAt:this.prep.publishedVersion!=null?at:this.prep.publishedAckAt,
            publishedAckStatus:this.prep.publishedVersion!=null?'acknowledged':this.prep.publishedAckStatus};
          this.saveCache(); }
        else this.ackError=res.message||'确认失败，请重试';
      },
      error:err=>{ this.ackBusy=false; this.ackError=err?.error?.message||'确认失败，请重试'; }
    });
  }
  /** 首页进度节点：pending/applied→scheduled→inRoom/operStart→operEnd 起（含复苏/返回病房/完成） */
  readonly phaseNodes=['已申请','已排班','手术中','已完成'];
  phaseIndex():number{
    switch(this.primary?.phase){
      case 'scheduled': return 1;
      case 'inRoom': case 'operStart': return 2;
      case 'operEnd': case 'anesEnd': case 'outRoom': case 'done': return 3;
      default: return 0;
    }
  }
  nextStep():string{
    if(this.prep?.stageTitle) return this.prep.stageTitle;
    if(this.primary?.phaseLabel) return '当前阶段：'+this.primary.phaseLabel+'，请留意消息通知';
    return '等待手术安排确认，请保持联络畅通';
  }
  fastingLabel():string{
    const f=this.prep?.fasting; if(!f) return '';
    if(f.foodCutoffPassed&&f.waterCutoffPassed) return '禁食禁饮时间已到';
    const h=f.hoursUntilNoFood??0, m=f.minutesRemainNoFood??0;
    return f.foodCutoffPassed?`禁食已到 · 距禁饮 ${h} 小时 ${m} 分`:`距禁食截止 ${h} 小时 ${m} 分`;
  }
}
