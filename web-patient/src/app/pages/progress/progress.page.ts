import { Component, OnInit, inject } from '@angular/core';
import { FmtDatePipe, FmtTextPipe, OperRoomPipe } from '../../core/format.pipe';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ApiService, Progress, Prep } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-progress',imports:[FmtDatePipe,FmtTextPipe, OperRoomPipe,RouterLink,BottomNavComponent,IconComponent],
templateUrl:'./progress.page.html',styleUrl:'./progress.page.scss'})
export class ProgressPage implements OnInit {
  private api=inject(ApiService); private route=inject(ActivatedRoute);
  data:Progress|null=null; prep:Prep|null=null; error=''; loading=true;
  operId=''; updatedAt:Date|null=null; refreshing=false;
  private pageCache=inject(PageCacheService);
  private loadSeq=0;
  ngOnInit(){
    this.operId=this.route.snapshot.paramMap.get('operId')||'';
    const cached=this.pageCache.get<{data:Progress;prep:Prep|null;updatedAt:string|null}>('progress:'+this.operId);
    if(cached){ this.data=cached.data; this.prep=cached.prep; this.updatedAt=cached.updatedAt?new Date(cached.updatedAt):null; }
    this.load();
  }
  load(){
    if(this.data) this.refreshing=true; else this.loading=true;
    this.error='';
    const seq=++this.loadSeq;
    this.api.progress(this.operId).subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false; this.refreshing=false;
        if(res.code===0){
          this.data=res.data;
          this.updatedAt=res.data.updatedAt?new Date(res.data.updatedAt):new Date();
          this.pageCache.set('progress:'+this.operId,{data:this.data,prep:this.prep,updatedAt:this.updatedAt?.toISOString()??null});
          this.api.prep(this.operId).subscribe({next:p=>{
            if(seq!==this.loadSeq || p.code!==0) return;
            this.prep=p.data;
            this.pageCache.set('progress:'+this.operId,{data:this.data,prep:this.prep,updatedAt:this.updatedAt?.toISOString()??null});
          },error:()=>{ /* 准备事项为补充信息：失败保留缓存旧值，不覆盖进度主体 */ }});
        } else this.error=res.message||'加载失败';
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.refreshing=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
