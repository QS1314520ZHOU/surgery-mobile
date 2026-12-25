import { Component, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ApiService, ConsultInfo } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({selector:'app-consult',imports:[IconComponent,RouterLink,BottomNavComponent],
templateUrl:'./consult.page.html',styleUrl:'./consult.page.scss'})
export class ConsultPage implements OnInit {
  private api=inject(ApiService); private route=inject(ActivatedRoute);
  data:ConsultInfo|null=null; error=''; loading=true; operId='';
  ngOnInit(){ this.operId=this.route.snapshot.paramMap.get('operId')||''; this.load(); }
  load(){
    this.loading=true; this.error='';
    this.api.consult(this.operId).subscribe({
      next:res=>{ this.loading=false; if(res.code===0) this.data=res.data; else this.error=res.message||'加载失败'; },
      error:err=>{ this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
}
