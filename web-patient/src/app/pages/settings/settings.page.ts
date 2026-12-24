import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink, Router } from '@angular/router';
import { ApiService, Profile } from '../../core/api.service';
import { TokenService } from '../../core/token.service';
import { UnreadService } from '../../core/unread.service';
import { PreferencesService } from '../../core/preferences.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({selector:'app-settings',imports:[DatePipe,RouterLink,BottomNavComponent],
templateUrl:'./settings.page.html',styleUrl:'./settings.page.scss'})
export class SettingsPage implements OnInit {
  private api=inject(ApiService); private tokens=inject(TokenService);
  private unread=inject(UnreadService); private router=inject(Router);
  prefs=inject(PreferencesService);
  profile:Profile|null=null; loading=true; error='';
  confirmUnbind=false; unbinding=false; unbindError='';
  ngOnInit(){ this.load(); }
  load(){
    this.loading=true; this.error='';
    this.api.profile().subscribe({
      next:res=>{ this.loading=false; if(res.code===0) this.profile=res.data; else this.error=res.message||'加载失败'; },
      error:err=>{ this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
  bindingLabel(){
    const s=this.profile?.bindingStatus;
    if(!s) return this.profile?'已绑定':'—';
    return ({bound:'已绑定',active:'已绑定',unbound:'未绑定',expired:'已过期'} as Record<string,string>)[s]||s;
  }
  toggleLargeText(){ this.prefs.setLargeText(!this.prefs.largeText); }
  unbind(){
    if(this.unbinding) return;
    if(!this.confirmUnbind){ this.confirmUnbind=true; this.unbindError=''; return; }
    this.unbinding=true; this.unbindError='';
    this.api.unbind().subscribe({
      next:res=>{
        this.unbinding=false;
        if(res.code===0){ this.tokens.clear(); this.unread.clear(); void this.router.navigateByUrl('/bind'); }
        else this.unbindError=res.message||'解绑失败，请重试';
      },
      error:err=>{ this.unbinding=false; this.unbindError=err?.error?.message||'解绑失败，请重试'; }
    });
  }
  cancelUnbind(){ this.confirmUnbind=false; this.unbindError=''; }
}
