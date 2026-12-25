import { Component, OnInit, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { FmtDatePipe, FmtTextPipe } from '../../core/format.pipe';
import { FormsModule } from '@angular/forms';
import { ApiService, SurgerySummary, PreopAnswers, PreopQuestionnaire } from '../../core/api.service';
import { BottomNavComponent } from '../../core/bottom-nav.component';
import { PageCacheService } from '../../core/page-cache.service';

@Component({selector:'app-preop-questionnaire',imports:[IconComponent,FmtDatePipe,FmtTextPipe,FormsModule,BottomNavComponent],
templateUrl:'./preop-questionnaire.page.html',styleUrl:'./preop-questionnaire.page.scss'})
export class PreopQuestionnairePage implements OnInit {
  private api=inject(ApiService);
  surgeries:SurgerySummary[]=[]; operId='';
  answers:PreopAnswers={allergy:'',medication:'',fasting:'',smoking:'',chronic:'',note:''};
  existing:PreopQuestionnaire|null=null;
  loading=true; loadError=''; submitting=false; error=''; submitted=false; confirmSubmit=false;
  existingError='';
  private idemKey=''; private idemSig='';
  private pageCache=inject(PageCacheService);
  private loadSeq=0; private existingSeq=0;
  /** 与后端问卷字段长度上限一致。 */
  private readonly limits:Record<keyof PreopAnswers,number>={
    allergy:500,medication:500,fasting:200,smoking:200,chronic:500,note:1000};

  ngOnInit(){
    const cached=this.pageCache.get<{surgeries:SurgerySummary[];operId:string;existing:PreopQuestionnaire|null}>('preop-questionnaire');
    if(cached){
      this.surgeries=cached.surgeries||[]; this.operId=cached.operId||'';
      this.existing=this.normalizeExisting(cached.existing);
      if(this.existing?.answers) this.answers={...this.blankAnswers(),...this.existing.answers};
    }
    this.load();
  }
  private saveCache(){
    this.pageCache.set('preop-questionnaire',{surgeries:this.surgeries,operId:this.operId,existing:this.existing});
  }
  load(){
    if(!this.surgeries.length) this.loading=true;
    this.loadError='';
    const seq=++this.loadSeq;
    this.api.surgeries().subscribe({
      next:res=>{
        if(seq!==this.loadSeq) return;
        this.loading=false;
        if(res.code!==0){ this.loadError=res.message||'加载失败'; return; }
        this.surgeries=res.data||[];
        if(!this.surgeries.some(s=>s.operId===this.operId)){
          const primary=this.surgeries.find(s=>s.phase!=='done'&&s.phase!=='cancelled'&&s.scheduleFlag!=='已完成')??this.surgeries[0];
          this.operId=primary?.operId||'';
          this.existing=null; this.answers=this.blankAnswers();
        }
        this.saveCache();
        if(this.operId) this.loadExisting();
      },
      error:err=>{ if(seq!==this.loadSeq) return; this.loading=false; this.loadError=err?.error?.message||'加载失败，请检查网络后重试'; }
    });
  }
  private blankAnswers():PreopAnswers{ return {allergy:'',medication:'',fasting:'',smoking:'',chronic:'',note:''}; }
  /** 后端无问卷返回 submitted:false 的空视图，绝不能当已提交锁死表单；审核意见字段 comment 归一化。 */
  private normalizeExisting(q:PreopQuestionnaire|null|undefined):PreopQuestionnaire|null{
    if(!q || q.submitted===false || (!q.answers && !q.submittedAt && !q.reviewStatus)) return null;
    return {...q,reviewComment:q.reviewComment||q.comment||undefined};
  }
  onSurgeryChange(){
    // 换台必须清掉上一台答卷，避免把 A 台答案提交到 B 台。
    this.existing=null; this.answers=this.blankAnswers();
    this.submitted=false; this.error=''; this.existingError=''; this.confirmSubmit=false;
    this.saveCache(); this.loadExisting();
  }
  loadExisting(){
    if(!this.operId) return;
    const operId=this.operId;
    const seq=++this.existingSeq;
    this.existingError='';
    this.api.preopQuestionnaire(operId).subscribe({
      next:res=>{
        if(seq!==this.existingSeq || operId!==this.operId) return;
        if(res.code!==0){ this.existingError='已填问卷加载失败，请重试后再填写，避免覆盖已提交内容'; return; }
        const data=res.data as PreopQuestionnaire|{list:PreopQuestionnaire[]}|null;
        const list=Array.isArray((data as {list?:PreopQuestionnaire[]})?.list)
          ? (data as {list:PreopQuestionnaire[]}).list : (data?[data as PreopQuestionnaire]:[]);
        this.existing=this.normalizeExisting(list.find(q=>!q.operId||q.operId===operId)??list[0]??null);
        this.answers=this.existing?.answers
          ? {...this.blankAnswers(),...this.existing.answers} : this.blankAnswers();
        this.saveCache();
      },
      // 加载失败时禁止按空白问卷提交覆盖已审核答卷（与小程序口径一致）。
      error:()=>{ if(seq===this.existingSeq && operId===this.operId)
        this.existingError='已填问卷加载失败，请重试后再填写，避免覆盖已提交内容'; }
    });
  }
  get reviewStatus(){ return this.existing?.reviewStatus||''; }
  get canEdit(){ return !this.existingError && (!this.existing || this.reviewStatus==='need_more'); }
  reviewLabel(){
    return ({pending:'待医护审核',reviewed:'医护已审核',approved:'医护已审核',need_more:'需补充信息'} as Record<string,string>)[this.reviewStatus]||'已提交';
  }
  private validate():boolean{
    const labels:Record<keyof PreopAnswers,string>={
      allergy:'过敏史',medication:'长期用药',fasting:'禁食情况',
      smoking:'吸烟饮酒',chronic:'慢性病',note:'补充说明'};
    const required:(keyof PreopAnswers)[]=['allergy','medication','fasting','smoking','chronic'];
    const missing=required.filter(k=>!String(this.answers[k]||'').trim()).map(k=>labels[k]);
    if(missing.length){ this.error='请填写：'+missing.join('、')+'（没有请填“无”）'; return false; }
    const over=(Object.keys(this.limits) as (keyof PreopAnswers)[])
      .filter(k=>String(this.answers[k]||'').trim().length>this.limits[k])
      .map(k=>`${labels[k]}不能超过 ${this.limits[k]} 字`);
    if(over.length){ this.error=over.join('；'); return false; }
    return true;
  }
  askSubmit(){
    if(this.submitting||!this.operId||!this.canEdit) return;
    this.error=''; this.submitted=false;
    if(!this.validate()) return;
    this.confirmSubmit=true;
  }
  submit(){
    if(this.submitting||!this.operId||!this.canEdit) return;
    this.error=''; this.submitted=false;
    if(!this.validate()){ this.confirmSubmit=false; return; }
    this.submitting=true;
    // 同一答卷重试复用幂等键（超时重试不重复落库）；改了内容才换新键。
    const sig=this.operId+'|'+JSON.stringify(this.answers);
    if(sig!==this.idemSig){ this.idemSig=sig;
      this.idemKey=globalThis.crypto?.randomUUID ? globalThis.crypto.randomUUID()
        : 'pq-'+Date.now()+'-'+Math.random().toString(36).slice(2,12); }
    this.api.submitPreopQuestionnaire(this.operId,{...this.answers},this.idemKey).subscribe({
      next:res=>{
        this.submitting=false;
        if(res.code===0){
          this.submitted=true; this.confirmSubmit=false; this.idemKey=''; this.idemSig='';
          this.existing={...(res.data||{}),operId:this.operId,answers:{...this.answers},
            reviewStatus:res.data?.reviewStatus||'pending',
            submittedAt:res.data?.submittedAt||new Date().toISOString()};
          this.saveCache();
        } else this.error=res.message||'提交失败，请重试';
      },
      error:err=>{ this.submitting=false; this.error=err?.error?.message||'提交失败，请重试'; }
    });
  }
}
