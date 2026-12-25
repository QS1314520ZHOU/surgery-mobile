import { Component, OnInit, inject } from '@angular/core';
import { FmtDatePipe } from '../../core/format.pipe';
import { FormsModule } from '@angular/forms';
import { ApiService, FamilyShare, FamilyShareScope, SurgerySummary } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { IconComponent } from '../../core/icon.component';
import { PlatformService } from '../../core/platform.service';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-family-shares',imports:[FmtDatePipe,FormsModule,BottomNavComponent,IconComponent],
templateUrl:'./family-shares.page.html',styleUrl:'./family-shares.page.scss'})
export class FamilySharesPage implements OnInit {
  private api=inject(ApiService); private platform=inject(PlatformService);
  surgeries:SurgerySummary[]=[]; shares:FamilyShare[]=[];
  operId=''; scope:FamilyShareScope='progress_waiting'; expiresInHours=72;
  loading=true; loadError='';
  creating=false; createError='';
  createdLink=''; shareMessage=''; copyFailed=false; sharing=false;
  shareFeedbackLink='';
  confirmRevokeToken=''; revokingToken=''; revokeError='';
  private pageCache=inject(PageCacheService);
  private loadSeq=0;
  private idemKey=''; private idemSig='';

  ngOnInit(){
    const cached=this.pageCache.get<{surgeries:SurgerySummary[];shares:FamilyShare[];operId:string}>('family-shares');
    if(cached){ this.surgeries=cached.surgeries||[]; this.shares=cached.shares||[]; this.operId=cached.operId||''; }
    this.load();
  }
  private saveCache(){
    this.pageCache.set('family-shares',{surgeries:this.surgeries,shares:this.shares,operId:this.operId});
  }
  load(){
    if(!this.surgeries.length && !this.shares.length) this.loading=true;
    this.loadError='';
    const seq=++this.loadSeq;
    let pending=2; let failed=false;
    const done=()=>{ if(seq===this.loadSeq && --pending<=0) this.loading=false; };
    this.api.surgeries().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        if(res.code===0){
          this.surgeries=res.data||[];
          const primary=this.surgeries.find(s=>s.phase!=='done'&&s.phase!=='cancelled'&&s.scheduleFlag!=='已完成')??this.surgeries[0];
          if(primary && !this.surgeries.some(s=>s.operId===this.operId)) this.operId=primary.operId;
          this.saveCache();
        } else if(!failed){ failed=true; this.loadError=res.message||'手术信息加载失败'; }
        done();
      },
      error:err=>{ if(seq!==this.loadSeq) return; if(!failed){ failed=true; this.loadError=err?.error?.message||'加载失败，请检查网络后重试'; } done(); }
    });
    this.api.familyShares().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        if(res.code===0){ this.shares=res.data?.list||[]; this.saveCache(); }
        else if(!failed){ failed=true; this.loadError=res.message||'授权列表加载失败'; }
        done();
      },
      error:err=>{ if(seq!==this.loadSeq) return; if(!failed){ failed=true; this.loadError=err?.error?.message||'加载失败，请检查网络后重试'; } done(); }
    });
  }
  shareLink(shareToken:string){
    return `${window.location.origin}/family/${encodeURIComponent(shareToken)}`;
  }
  create(){
    if(this.creating||!this.operId) return;
    this.creating=true; this.createError=''; this.shareMessage=''; this.copyFailed=false; this.shareFeedbackLink='';
    const req={operId:this.operId,scope:this.scope,expiresInHours:this.expiresInHours};
    const sig=JSON.stringify(req);
    if(sig!==this.idemSig){ this.idemSig=sig;
      this.idemKey=globalThis.crypto?.randomUUID ? globalThis.crypto.randomUUID()
        : 'fs-'+Date.now()+'-'+Math.random().toString(36).slice(2,12); }
    this.api.createFamilyShare(req,this.idemKey).subscribe({
      next:res=>{
        this.creating=false;
        if(res.code===0 && res.data?.shareToken){
          this.createdLink=this.shareLink(res.data.shareToken);
          const created:FamilyShare={...res.data,operId:res.data.operId||this.operId,
            scope:res.data.scope||this.scope,status:res.data.status||'active',
            createdAt:res.data.createdAt||new Date().toISOString()};
          this.idemKey=''; this.idemSig='';
          this.shares=[created,...this.shares.filter(s=>s.shareToken!==created.shareToken)];
          this.saveCache();
        } else this.createError=res.message||'创建授权失败，请重试';
      },
      error:err=>{ this.creating=false; this.createError=err?.error?.message||'创建授权失败，请重试'; }
    });
  }
  async shareFamilyLink(link:string, feedbackKey=link){
    if(this.sharing) return;
    this.sharing=true; this.shareMessage=''; this.copyFailed=false; this.shareFeedbackLink=feedbackKey;
    try{
      // 小程序内通知宿主分享，网页走系统分享/复制兜底（见 PlatformService）。
      const result=await this.platform.shareLink({title:'家属查看手术进度',url:link,
        text:'打开链接即可查看脱敏手术进度'});
      if(result.ok && result.method==='clipboard') this.shareMessage='链接已复制，发给家属即可';
      else if(result.ok) this.shareMessage='已调起分享，请选择家属发送';
      else if(result.method!=='webShare') this.copyFailed=true;
      // webShare 且未成功多为用户取消，不报错打扰。
    }catch{
      this.copyFailed=true;
    }finally{ this.sharing=false; }
  }
  askRevoke(share:FamilyShare){ this.confirmRevokeToken=share.shareToken; this.revokeError=''; }
  cancelRevoke(){ this.confirmRevokeToken=''; }
  revoke(share:FamilyShare){
    if(this.revokingToken) return;
    this.revokingToken=share.shareToken; this.revokeError='';
    this.api.revokeFamilyShare(share.shareToken).subscribe({
      next:res=>{
        this.revokingToken='';
        if(res.code===0){
          share.status=res.data?.status||'revoked';
          this.saveCache();
          this.confirmRevokeToken='';
          if(this.createdLink===this.shareLink(share.shareToken)) this.createdLink='';
        } else this.revokeError=res.message||'撤销失败，请重试';
      },
      error:err=>{ this.revokingToken=''; this.revokeError=err?.error?.message||'撤销失败，请重试'; }
    });
  }
  statusOf(share:FamilyShare):'active'|'expired'|'revoked'{
    if(share.status==='revoked') return 'revoked';
    if(share.status==='expired') return 'expired';
    if(share.expiresAt && new Date(share.expiresAt).getTime()<=Date.now()) return 'expired';
    return 'active';
  }
  statusLabel(share:FamilyShare){
    return {active:'生效中',expired:'已过期',revoked:'已撤销'}[this.statusOf(share)];
  }
  scopeLabel(scope?:string){
    return scope==='progress_waiting' ? '进度 + 等候提示' : '仅手术进度';
  }
  surgeryName(operId:string){
    const s=this.surgeries.find(x=>x.operId===operId);
    return s?.operName||'手术安排';
  }
}
