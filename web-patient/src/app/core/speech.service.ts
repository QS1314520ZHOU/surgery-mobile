import { Injectable } from '@angular/core';

/**
 * 语音朗读（适老化）：基于浏览器 speechSynthesis，中文语音优先。
 * 不支持的环境（部分微信 webview）supported=false，调用方隐藏朗读按钮。
 * 同一时间只朗读一段；再次点击同一段或调用 stop() 停止。
 */
@Injectable({providedIn:'root'})
export class SpeechService {
  readonly supported = typeof window!=='undefined'
    && 'speechSynthesis' in window && typeof SpeechSynthesisUtterance!=='undefined';
  /** 当前正在朗读的条目标识，空表示未在朗读 */
  speakingId='';

  toggle(id:string, text:string){
    if(!this.supported) return;
    if(this.speakingId===id){ this.stop(); return; }
    this.stop();
    const clean=(text||'').replace(/\s+/g,' ').trim();
    if(!clean) return;
    const utter=new SpeechSynthesisUtterance(clean);
    utter.lang='zh-CN';
    utter.rate=0.95;
    const voices=window.speechSynthesis.getVoices();
    const zh=voices.find(v=>/^zh([-_]|$)/i.test(v.lang)) || voices.find(v=>/chinese|中文|普通话/i.test(v.name));
    if(zh) utter.voice=zh;
    utter.onend=()=>{ if(this.speakingId===id) this.speakingId=''; };
    utter.onerror=()=>{ if(this.speakingId===id) this.speakingId=''; };
    this.speakingId=id;
    window.speechSynthesis.speak(utter);
  }

  stop(){
    if(!this.supported) return;
    window.speechSynthesis.cancel();
    this.speakingId='';
  }
}
