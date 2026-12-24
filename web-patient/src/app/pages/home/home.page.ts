import { IconComponent } from '../../core/icon.component';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { Router, RouterLink } from '@angular/router';
import { ApiService, SurgerySummary, Prep, MessageItem } from '../../core/api.service';

@Component({selector:'app-home',imports:[DatePipe,RouterLink,IconComponent,BottomNavComponent],
templateUrl:'./home.page.html',styleUrl:'./home.page.scss'})
export class HomePage implements OnInit {
  private api=inject(ApiService); private router=inject(Router);
  list:SurgerySummary[]=[]; prep:Prep|null=null; primary:SurgerySummary|null=null;
  loading=true; error=''; prepLoading=false; prepError='';
  checked:Record<string,boolean>={};
  unreadMessages:MessageItem[]=[];
  ackBusy=false; ackError='';

  ngOnInit(){ this.load(); }
  load(){
    this.loading=true; this.error=''; this.prep=null; this.primary=null; this.prepError='';
    this.loadUnread();
    this.api.surgeries().subscribe({
      next:res=>{
        this.loading=false;
        if(res.code!==0){ this.error=res.message||'加载失败'; return; }
        this.list=res.data||[];
        this.primary=this.list.find(s=>s.phase!=='done'&&s.scheduleFlag!=='已完成')??this.list[0]??null;
        if(this.primary){
          try{ this.checked=JSON.parse(localStorage.getItem('prep-notes:'+this.primary.operId)||'{}'); }catch{ this.checked={}; }
          this.loadPrep();
        }
      },
      error:err=>{ this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
  loadUnread(){
    this.api.messages().subscribe({
      next:res=>{ if(res.code===0) this.unreadMessages=(res.data.list||[]).filter(m=>!m.read).slice(0,3); },
      error:()=>{ this.unreadMessages=[]; }
    });
  }
  loadPrep(){
    if(!this.primary) return;
    this.prepLoading=true; this.prepError='';
    this.api.prep(this.primary.operId).subscribe({
      next:res=>{ this.prepLoading=false; if(res.code===0) this.prep=res.data; else this.prepError=res.message||'准备事项加载失败'; },
      error:err=>{ this.prepLoading=false; this.prepError=err?.error?.message||'准备事项加载失败'; }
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
  acknowledge(){
    if(!this.primary||!this.prep||this.ackBusy||this.prep.acknowledgedAt) return;
    this.ackBusy=true; this.ackError='';
    this.api.ackPrep(this.primary.operId,this.prep.contentVersion).subscribe({
      next:res=>{
        this.ackBusy=false;
        if(res.code===0 && this.prep) this.prep={...this.prep,acknowledgedAt:res.data?.acknowledgedAt||new Date().toISOString()};
        else this.ackError=res.message||'确认失败，请重试';
      },
      error:err=>{ this.ackBusy=false; this.ackError=err?.error?.message||'确认失败，请重试'; }
    });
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
