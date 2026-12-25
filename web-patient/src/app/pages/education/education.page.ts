import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { FmtDatePipe, FmtTextPipe } from '../../core/format.pipe';
import { ApiService, EducationItem, EducationStage } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { SpeechService } from '../../core/speech.service';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-education',imports:[IconComponent,FmtDatePipe,FmtTextPipe,BottomNavComponent],
templateUrl:'./education.page.html',styleUrl:'./education.page.scss'})
export class EducationPage implements OnInit, OnDestroy {
  private api=inject(ApiService);
  speech=inject(SpeechService);
  private pageCache=inject(PageCacheService);
  items:EducationItem[]=[]; openId=''; loading=true; error='';
  stage:EducationStage='all';
  private loadSeq=0;
  stages:{value:EducationStage;label:string}[]=[
    {value:'all',label:'全部'},{value:'preop',label:'术前'},
    {value:'day',label:'手术当天'},{value:'postop',label:'术后'}];
  ngOnInit(){
    // 返回保留上次阶段与列表，后台刷新不整页闪 loading。
    const cached=this.pageCache.get<{stage:EducationStage;items:EducationItem[]}>('education');
    if(cached){ this.stage=cached.stage; this.loadedStage=cached.stage; this.items=cached.items||[]; this.openId=this.items[0]?.id||''; }
    this.load();
  }
  ngOnDestroy(){ if(this.speech.speakingId.startsWith('edu:')) this.speech.stop(); }
  private loadedStage:EducationStage='all';
  setStage(s:EducationStage){ if(this.stage===s) return; this.stage=s; this.load(); }
  load(){
    if(!this.items.length) this.loading=true;
    this.error='';
    const seq=++this.loadSeq;
    this.api.education(this.stage).subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false;
        if(res.code!==0){ this.error=res.message||'加载失败';
          if(this.items.length) this.stage=this.loadedStage; return; }
        let items=res.data.items||[];
        // 兼容旧后端未返回 stage 时不误过滤
        if(this.stage!=='all' && items.some(i=>i.stage)) items=items.filter(i=>i.stage===this.stage);
        this.items=items; this.loadedStage=this.stage;
        this.openId=this.items[0]?.id||'';
        this.pageCache.set('education',{stage:this.stage,items:this.items});
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.error=err?.error?.message||'加载失败，请检查网络后重试';
        // 切换阶段失败时页签回退到列表实际所属阶段，避免标签与内容不一致。
        if(this.items.length) this.stage=this.loadedStage; }
    });
  }
  toggle(id:string){ this.openId=this.openId===id?'':id; if(this.openId!==id) this.speech.stop(); }
  speak(item:EducationItem){ this.speech.toggle('edu:'+item.id,item.title+'。'+item.body); }
  stageLabel(s?:string){ return ({preop:'术前',day:'手术当天',postop:'术后'} as Record<string,string>)[s||'']||''; }
}
