import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService, SurgerySummary } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';

@Component({selector:'app-surgeries',imports:[DatePipe,RouterLink,BottomNavComponent,IconComponent],
templateUrl:'./surgeries.page.html',styleUrl:'./surgeries.page.scss'})
export class SurgeriesPage implements OnInit {
  private api=inject(ApiService);
  list:SurgerySummary[]=[]; loading=true; error='';
  ngOnInit(){ this.load(); }
  load(){
    this.loading=true; this.error='';
    this.api.surgeries().subscribe({
      next:res=>{ this.loading=false; if(res.code===0) this.list=res.data||[]; else this.error=res.message||'加载失败'; },
      error:err=>{ this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
