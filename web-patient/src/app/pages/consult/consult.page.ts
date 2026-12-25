import { Component, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { PageCacheService } from '../../core/page-cache.service';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ApiService, ConsultInfo } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { FmtTextPipe } from '../../core/format.pipe';

@Component({selector:'app-consult',imports:[IconComponent,FmtTextPipe,RouterLink,BottomNavComponent],
templateUrl:'./consult.page.html',styleUrl:'./consult.page.scss'})
export class ConsultPage implements OnInit {
  private api=inject(ApiService); private route=inject(ActivatedRoute);
  data:ConsultInfo|null=null; error=''; loading=true; operId='';
  private pageCache=inject(PageCacheService);
  private loadSeq=0;
  ngOnInit(){
    this.operId=this.route.snapshot.paramMap.get('operId')||'';
    this.data=this.pageCache.get<ConsultInfo>('consult:'+this.operId);
    this.load();
  }
  load(){
    if(!this.data) this.loading=true;
    this.error='';
    const seq=++this.loadSeq;
    this.api.consult(this.operId).subscribe({
      next:res=>{ if(seq!==this.loadSeq) return; this.loading=false;
        if(res.code===0){ this.data=res.data; this.pageCache.set('consult:'+this.operId,this.data); }
        else this.error=res.message||'加载失败'; },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
