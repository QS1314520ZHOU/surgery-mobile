import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ApiService, Progress, Prep } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';

@Component({selector:'app-progress',imports:[DatePipe,RouterLink,BottomNavComponent,IconComponent],
templateUrl:'./progress.page.html',styleUrl:'./progress.page.scss'})
export class ProgressPage implements OnInit {
  private api=inject(ApiService); private route=inject(ActivatedRoute);
  data:Progress|null=null; prep:Prep|null=null; error=''; loading=true;
  operId=''; updatedAt:Date|null=null; refreshing=false;
  ngOnInit(){ this.operId=this.route.snapshot.paramMap.get('operId')||''; this.load(); }
  load(){
    if(this.data) this.refreshing=true; else this.loading=true;
    this.error='';
    this.api.progress(this.operId).subscribe({
      next:res=>{
        this.loading=false; this.refreshing=false;
        if(res.code===0){
          this.data=res.data;
          this.updatedAt=res.data.updatedAt?new Date(res.data.updatedAt):new Date();
          this.api.prep(this.operId).subscribe({next:p=>{ if(p.code===0) this.prep=p.data; }});
        } else this.error=res.message||'加载失败';
      },
      error:err=>{ this.loading=false; this.refreshing=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
