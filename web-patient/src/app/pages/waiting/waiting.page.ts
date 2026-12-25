import { Component, OnInit, OnDestroy, inject } from '@angular/core';
import { FmtDatePipe, FmtTextPipe, OperRoomPipe, NameInitialPipe } from '../../core/format.pipe';
import { ActivatedRoute } from '@angular/router';
import { ApiService, WaitingInfo } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-waiting',imports:[FmtDatePipe,FmtTextPipe, OperRoomPipe, NameInitialPipe,BottomNavComponent,IconComponent],
templateUrl:'./waiting.page.html',styleUrl:'./waiting.page.scss'})
export class WaitingPage implements OnInit, OnDestroy {
  private api=inject(ApiService); private route=inject(ActivatedRoute);
  data:WaitingInfo|null=null; error=''; loading=true; refreshing=false; operId='';
  updatedAt:Date|null=null; private timer?:ReturnType<typeof setInterval>;
  private pageCache=inject(PageCacheService);
  private loadSeq=0;
  ngOnInit(){
    this.operId=this.route.snapshot.paramMap.get('operId')||'';
    const cached=this.pageCache.get<{data:WaitingInfo;updatedAt:string|null}>('waiting:'+this.operId);
    if(cached){ this.data=cached.data; this.updatedAt=cached.updatedAt?new Date(cached.updatedAt):null; }
    this.load();
    this.timer=setInterval(()=>this.load(true),60000);
  }
  ngOnDestroy(){ if(this.timer) clearInterval(this.timer); }
  load(auto=false){
    if(auto && typeof document!=='undefined' && document.hidden) return;
    if(this.data) this.refreshing=true; else if(!auto) this.loading=true;
    if(!auto) this.error='';
    const seq=++this.loadSeq;
    this.api.waiting(this.operId).subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false; this.refreshing=false;
        if(res.code===0){ this.data=res.data; this.error='';
          this.updatedAt=res.data.updatedAt?new Date(res.data.updatedAt):new Date();
          this.pageCache.set('waiting:'+this.operId,{data:this.data,updatedAt:this.updatedAt.toISOString()}); }
        else this.error=res.message||'加载失败';
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.refreshing=false;
        this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
