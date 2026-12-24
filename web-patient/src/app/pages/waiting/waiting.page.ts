import { Component, OnInit, OnDestroy, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute } from '@angular/router';
import { ApiService, WaitingInfo } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';

@Component({selector:'app-waiting',imports:[DatePipe,BottomNavComponent,IconComponent],
templateUrl:'./waiting.page.html',styleUrl:'./waiting.page.scss'})
export class WaitingPage implements OnInit, OnDestroy {
  private api=inject(ApiService); private route=inject(ActivatedRoute);
  data:WaitingInfo|null=null; error=''; loading=true; refreshing=false; operId='';
  updatedAt:Date|null=null; private timer?:ReturnType<typeof setInterval>;
  ngOnInit(){
    this.operId=this.route.snapshot.paramMap.get('operId')||'';
    this.load();
    this.timer=setInterval(()=>this.load(true),60000);
  }
  ngOnDestroy(){ if(this.timer) clearInterval(this.timer); }
  load(auto=false){
    if(this.data) this.refreshing=true; else if(!auto) this.loading=true;
    if(!auto) this.error='';
    this.api.waiting(this.operId).subscribe({
      next:res=>{
        this.loading=false; this.refreshing=false;
        if(res.code===0){ this.data=res.data; this.error='';
          this.updatedAt=res.data.updatedAt?new Date(res.data.updatedAt):new Date(); }
        else this.error=res.message||'加载失败';
      },
      error:err=>{ this.loading=false; this.refreshing=false;
        this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
