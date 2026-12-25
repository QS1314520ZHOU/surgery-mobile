import { Component, OnInit, inject } from '@angular/core';
import { FmtDatePipe, NameInitialPipe } from '../../core/format.pipe';
import { RouterLink, Router } from '@angular/router';
import { ApiService, PlatformConfig, Profile } from '../../core/api.service';
import { PlatformService } from '../../core/platform.service';
import { TokenService } from '../../core/token.service';
import { UnreadService } from '../../core/unread.service';
import { PreferencesService } from '../../core/preferences.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-settings',imports:[FmtDatePipe, NameInitialPipe,RouterLink,BottomNavComponent,IconComponent],
templateUrl:'./settings.page.html',styleUrl:'./settings.page.scss'})
export class SettingsPage implements OnInit {
  private api=inject(ApiService); private tokens=inject(TokenService);
  private unread=inject(UnreadService); private router=inject(Router);
  prefs=inject(PreferencesService); private platform=inject(PlatformService);
  private pageCache=inject(PageCacheService);
  private loadSeq=0;
  profile:Profile|null=null; loading=true; error='';
  confirmUnbind=false; unbinding=false; unbindError='';
  platformConfig:PlatformConfig|null=null;
  subscribing=false; subscribeMessage='';
  ngOnInit(){
    this.profile=this.pageCache.get<Profile>('profile');
    this.load(); this.loadPlatformConfig();
  }
  private loadPlatformConfig(){
    // 平台配置接口可能尚未上线：失败静默，按未开通展示，不阻断个人中心。
    this.api.platformConfig().subscribe({
      next:res=>{ if(res.code===0) this.platformConfig=res.data||null; },
      error:()=>{ this.platformConfig=null; }
    });
  }
  get inMiniProgram(){ return this.platform.isWechatMiniProgram(); }
  get subscribeTemplateIds():string[]{
    const c=this.platformConfig; if(!c) return [];
    if(c.subscribeTemplates?.length) return c.subscribeTemplates.filter(Boolean);
    if(c.subscribeTemplateIds?.length) return c.subscribeTemplateIds.filter(Boolean);
    if(Array.isArray(c.templates)) return c.templates.filter(Boolean);
    if(c.templates) return Object.values(c.templates).filter(Boolean);
    return [];
  }
  get subscribeEnabled(){
    return !!(this.platformConfig?.wechatMiniEnabled ?? this.platformConfig?.subscribeMessageEnabled) && this.subscribeTemplateIds.length>0;
  }
  async requestSubscribe(){
    if(this.subscribing||!this.subscribeEnabled) return;
    this.subscribing=true; this.subscribeMessage='';
    try{
      const result=await this.platform.requestSubscribeMessage(this.subscribeTemplateIds);
      this.subscribeMessage={
        accepted:'已开启订阅提醒，手术进度变化时将通过微信通知您',
        rejected:'未开启订阅提醒，可稍后再试；站内消息仍可查看',
        unsupported:'当前环境暂不支持订阅消息，请在小程序内开启',
        failed:'开启失败，请稍后再试；站内消息仍可查看'
      }[result.status];
    }finally{ this.subscribing=false; }
  }
  load(){
    if(!this.profile) this.loading=true;
    this.error='';
    const seq=++this.loadSeq;
    this.api.profile().subscribe({
      next:res=>{ if(seq!==this.loadSeq) return; this.loading=false;
        if(res.code===0){ this.profile=res.data; this.pageCache.set('profile',this.profile); }
        else this.error=res.message||'加载失败'; },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试'; }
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
        if(res.code===0){ this.pageCache.clear(); this.tokens.clear(); this.unread.clear(); void this.router.navigateByUrl('/bind'); }
        else this.unbindError=res.message||'解绑失败，请重试';
      },
      error:err=>{ this.unbinding=false; this.unbindError=err?.error?.message||'解绑失败，请重试'; }
    });
  }
  cancelUnbind(){ this.confirmUnbind=false; this.unbindError=''; }
}
