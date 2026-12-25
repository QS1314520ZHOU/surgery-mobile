import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { Subscription } from 'rxjs';
import { RealtimeService } from '../../core/realtime.service';
import { DatePipe } from '@angular/common';
import { Router } from '@angular/router';
import { ApiService, MessageItem } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({selector:'app-messages',imports:[IconComponent,DatePipe,BottomNavComponent],
templateUrl:'./messages.page.html',styleUrl:'./messages.page.scss'})
export class MessagesPage implements OnInit, OnDestroy {
  private api=inject(ApiService); private router=inject(Router);
  private realtime=inject(RealtimeService); private subs=new Subscription();
  list:MessageItem[]=[]; unreadCount=0; loading=true; error=''; markingId='';
  ackingId=''; ackError='';
  ngOnInit(){
    this.load();
    // 实时事件到达时静默刷新列表（不闪加载态）。
    this.subs.add(this.realtime.events$.subscribe(()=>this.load(true)));
  }
  ngOnDestroy(){ this.subs.unsubscribe(); }
  load(silent=false){
    if(!silent) this.loading=true;
    this.error='';
    this.api.messages().subscribe({
      next:res=>{
        this.loading=false;
        if(res.code!==0){ this.error=res.message||'加载失败'; return; }
        this.list=res.data.list||[];
        this.unreadCount=res.data.unreadCount ?? this.list.filter(m=>!m.read).length;
      },
      error:err=>{ this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
  typeLabel(t?:string){
    return ({schedule:'排班通知',schedule_change:'排班变更',change:'排班变更',
      progress:'进度提醒',prep:'术前准备',education:'宣教',
      survey:'术后随访',urgent:'重要通知',system:'系统通知',notice:'通知'} as Record<string,string>)[t||'']||'通知';
  }
  open(m:MessageItem){
    const go=()=>{ if(m.operId) void this.router.navigate(['/progress',m.operId]); };
    if(m.read){ go(); return; }
    if(this.markingId) return;
    this.markingId=m.id;
    this.api.markMessageRead(m.id).subscribe({
      next:res=>{
        this.markingId='';
        if(res.code===0){ m.read=true; this.unreadCount=Math.max(0,this.unreadCount-1); }
        go();
      },
      error:()=>{ this.markingId=''; go(); }
    });
  }
  /** 排班变更等重要通知的确认回执：确认后医护端可看到回执时间。 */
  ack(m:MessageItem){
    if(this.ackingId||m.ackedAt) return;
    this.ackingId=m.id; this.ackError='';
    this.api.ackMessage(m.id).subscribe({
      next:res=>{
        this.ackingId='';
        if(res.code===0){
          m.ackedAt=res.data?.ackedAt||new Date().toISOString();
          if(!m.read){ m.read=true; this.unreadCount=Math.max(0,this.unreadCount-1); }
        } else this.ackError=res.message||'确认失败，请重试';
      },
      error:err=>{ this.ackingId=''; this.ackError=err?.error?.message||'确认失败，请重试'; }
    });
  }
}
