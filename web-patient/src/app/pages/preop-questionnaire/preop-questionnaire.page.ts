import { Component, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService, SurgerySummary, PreopAnswers, PreopQuestionnaire } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';

@Component({selector:'app-preop-questionnaire',imports:[IconComponent,DatePipe,FormsModule,BottomNavComponent],
templateUrl:'./preop-questionnaire.page.html',styleUrl:'./preop-questionnaire.page.scss'})
export class PreopQuestionnairePage implements OnInit {
  private api=inject(ApiService);
  surgeries:SurgerySummary[]=[]; operId='';
  answers:PreopAnswers={allergy:'',medication:'',fasting:'',smoking:'',chronic:'',note:''};
  existing:PreopQuestionnaire|null=null;
  loading=true; loadError=''; submitting=false; error=''; submitted=false;

  ngOnInit(){ this.load(); }
  load(){
    this.loading=true; this.loadError='';
    this.api.surgeries().subscribe({
      next:res=>{
        this.loading=false;
        if(res.code!==0){ this.loadError=res.message||'加载失败'; return; }
        this.surgeries=res.data||[];
        const primary=this.surgeries.find(s=>s.phase!=='done'&&s.scheduleFlag!=='已完成')??this.surgeries[0];
        this.operId=primary?.operId||'';
        if(this.operId) this.loadExisting();
      },
      error:err=>{ this.loading=false; this.loadError=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
  onSurgeryChange(){ this.existing=null; this.submitted=false; this.error=''; this.loadExisting(); }
  loadExisting(){
    if(!this.operId) return;
    this.api.preopQuestionnaire(this.operId).subscribe({
      next:res=>{
        if(res.code!==0) return;
        const data=res.data as PreopQuestionnaire|{list:PreopQuestionnaire[]}|null;
        const list=Array.isArray((data as {list?:PreopQuestionnaire[]})?.list)
          ? (data as {list:PreopQuestionnaire[]}).list : (data?[data as PreopQuestionnaire]:[]);
        this.existing=list.find(q=>!q.operId||q.operId===this.operId)??list[0]??null;
        if(this.existing?.answers) this.answers={...this.answers,...this.existing.answers};
      },
      error:()=>{ /* 尚无问卷或接口未就绪：保留空白表单可填写 */ }
    });
  }
  get reviewStatus(){ return this.existing?.reviewStatus||''; }
  get canEdit(){ return !this.existing || this.reviewStatus==='need_more'; }
  reviewLabel(){
    return ({pending:'待医护审核',approved:'医护已审核',need_more:'需补充信息'} as Record<string,string>)[this.reviewStatus]||'已提交';
  }
  submit(){
    if(this.submitting||!this.operId||!this.canEdit) return;
    this.error=''; this.submitted=false;
    const required:[keyof PreopAnswers,string][]=[
      ['allergy','过敏史'],['medication','长期用药'],['fasting','禁食情况'],
      ['smoking','吸烟饮酒'],['chronic','慢性病']];
    const missing=required.filter(([k])=>!String(this.answers[k]||'').trim()).map(([,label])=>label);
    if(missing.length){ this.error='请填写：'+missing.join('、')+'（没有请填“无”）'; return; }
    this.submitting=true;
    this.api.submitPreopQuestionnaire(this.operId,{...this.answers}).subscribe({
      next:res=>{
        this.submitting=false;
        if(res.code===0){
          this.submitted=true;
          this.existing={...(res.data||{}),operId:this.operId,answers:{...this.answers},
            reviewStatus:res.data?.reviewStatus||'pending',
            submittedAt:res.data?.submittedAt||new Date().toISOString()};
        } else this.error=res.message||'提交失败，请重试';
      },
      error:err=>{ this.submitting=false; this.error=err?.error?.message||'提交失败，请重试'; }
    });
  }
}
