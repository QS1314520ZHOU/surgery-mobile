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
  ackBusy=false; ackError=''; prepError='';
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
            if(seq!==this.loadSeq) return;
            if(p.code!==0){ if(!this.prep) this.prepError=p.message||'准备事项加载失败'; return; }
            this.prep=p.data; this.prepError='';
            this.pageCache.set('progress:'+this.operId,{data:this.data,prep:this.prep,updatedAt:this.updatedAt?.toISOString()??null});
          },error:err=>{ if(seq===this.loadSeq && !this.prep)
            this.prepError=err?.error?.message||'准备事项加载失败'; }});
        } else this.error=res.message||'加载失败';
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.refreshing=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
  get prepAckNeeded(){ return !!this.prep && (!this.prep.acknowledgedAt || this.prep.publishedAckStatus==='pending'); }
  acknowledge(){
    if(!this.prep||this.ackBusy||!this.prepAckNeeded) return;
    this.ackBusy=true; this.ackError='';
    this.api.ackPrep(this.operId,this.prep.contentVersion,this.prep.publishedVersion).subscribe({
      next:res=>{ this.ackBusy=false;
        if(res.code===0 && this.prep){ const at=res.data?.acknowledgedAt||new Date().toISOString();
          this.prep={...this.prep,acknowledgedAt:this.prep.acknowledgedAt||at,
            publishedAckAt:this.prep.publishedVersion!=null?at:this.prep.publishedAckAt,
            publishedAckStatus:this.prep.publishedVersion!=null?'acknowledged':this.prep.publishedAckStatus};
          this.pageCache.set('progress:'+this.operId,{data:this.data,prep:this.prep,updatedAt:this.updatedAt?.toISOString()??null});
        } else this.ackError=res.message||'确认失败，请重试'; },
      error:err=>{ this.ackBusy=false; this.ackError=err?.error?.message||'确认失败，请重试'; }
    });
  }
}
