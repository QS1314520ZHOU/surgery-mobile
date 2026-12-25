import { Component, OnInit, inject } from '@angular/core';
import { FmtDatePipe, OperRoomPipe } from '../../core/format.pipe';
import { RouterLink } from '@angular/router';
import { ApiService, SurgerySummary } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-surgeries',imports:[FmtDatePipe, OperRoomPipe,RouterLink,BottomNavComponent,IconComponent],
templateUrl:'./surgeries.page.html',styleUrl:'./surgeries.page.scss'})
export class SurgeriesPage implements OnInit {
  private api=inject(ApiService);
  list:SurgerySummary[]=[]; loading=true; error='';
  private pageCache=inject(PageCacheService);
  private loadSeq=0;
  ngOnInit(){
    const cached=this.pageCache.get<SurgerySummary[]>('surgeries');
    if(cached) this.list=cached;
    this.load();
  }
  load(){
    if(!this.list.length) this.loading=true;
    this.error='';
    const seq=++this.loadSeq;
    this.api.surgeries().subscribe({
      next:res=>{ if(seq!==this.loadSeq) return; this.loading=false;
        if(res.code===0){ this.list=res.data||[]; this.pageCache.set('surgeries',this.list); }
        else this.error=res.message||'加载失败'; },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
