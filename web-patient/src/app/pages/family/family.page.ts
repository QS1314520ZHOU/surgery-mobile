import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { FmtDatePipe, FmtTextPipe, OperRoomPipe } from '../../core/format.pipe';
import { ActivatedRoute } from '@angular/router';
import { ApiService, FamilyView } from '../../core/api.service';
import { IconComponent } from '../../core/icon.component';

@Component({selector:'app-family',imports:[FmtDatePipe,FmtTextPipe, OperRoomPipe,IconComponent],
templateUrl:'./family.page.html',styleUrl:'./family.page.scss'})
export class FamilyPage implements OnInit, OnDestroy {
  private api=inject(ApiService); private route=inject(ActivatedRoute);
  data:FamilyView|null=null;
  loading=true; refreshing=false;
  invalidTitle=''; invalidBody=''; error='';
  updatedAt:Date|null=null;
  private token=''; private timer?:ReturnType<typeof setInterval>;
  private loadSeq=0;

  ngOnInit(){
    this.token=this.route.snapshot.paramMap.get('token')||'';
    this.load();
    this.timer=setInterval(()=>this.load(true),60000);
  }
  ngOnDestroy(){ if(this.timer) clearInterval(this.timer); }
  load(auto=false){
    if(auto && typeof document!=='undefined' && document.hidden) return;
    if(this.invalidTitle && auto) return;
    if(this.data) this.refreshing=true; else if(!auto) this.loading=true;
    if(!auto) this.error='';
    const seq=++this.loadSeq;
    this.api.familyView(this.token).subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false; this.refreshing=false;
        if(res.code===0 && res.data){
          this.data={...res.data,nodes:res.data.nodes||[]};
          this.invalidTitle=''; this.invalidBody=''; this.error='';
          this.updatedAt=res.data.updatedAt?new Date(res.data.updatedAt):new Date();
        } else {
          this.markInvalid(res.code,res.message);
        }
      },
      error:err=>{
        if(seq!==this.loadSeq) return;
        this.loading=false; this.refreshing=false;
        const status=err?.status as number|undefined;
        const message=err?.error?.message as string|undefined;
        if(status===401||status===403||status===404||status===410){
          this.markInvalid(status,message);
        } else if(this.data){
          this.error='刷新失败，显示的是上次更新的进度';
        } else {
          this.error=message||'加载失败，请检查网络后重试';
        }
      }
    });
  }
  private markInvalid(code?:number,message?:string){
    this.data=null;
    const text=message||'';
    if(code===410||/过期|到期|expired/i.test(text)){
      this.invalidTitle='授权已过期';
      this.invalidBody='这个查看链接已超过有效期。如需继续查看，请联系患者重新生成授权链接。';
    } else if(/撤销|revoked/i.test(text)){
      this.invalidTitle='授权已被撤销';
      this.invalidBody='患者已撤销这个查看链接。如需继续查看，请联系患者重新授权。';
    } else {
      this.invalidTitle='链接无效';
      this.invalidBody='这个查看链接不存在或已失效，请确认链接是否完整，或联系患者重新发送。';
    }
  }
  scopeLabel(){
    return this.data?.scope==='progress' ? '仅手术进度' : '进度 + 等候提示';
  }
}
