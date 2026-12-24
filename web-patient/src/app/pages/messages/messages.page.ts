import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { Router } from '@angular/router';
import { ApiService, MessageItem } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({selector:'app-messages',imports:[DatePipe,BottomNavComponent],
templateUrl:'./messages.page.html',styleUrl:'./messages.page.scss'})
export class MessagesPage implements OnInit {
  private api=inject(ApiService); private router=inject(Router);
  list:MessageItem[]=[]; unreadCount=0; loading=true; error=''; markingId='';
  ngOnInit(){ this.load(); }
  load(){
    this.loading=true; this.error='';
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
    return ({schedule:'排班通知',progress:'进度提醒',prep:'术前准备',education:'宣教',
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
}
