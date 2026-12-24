import { bootstrapApplication } from '@angular/platform-browser';
import { appConfig } from './app/app.config';
import { AppComponent } from './app/app.component';

// 演示/调试：支持 ?token= 直接注入会话（生产由登录流程写入）
const qToken = new URLSearchParams(location.search).get('token');
if (qToken) {
  localStorage.setItem('surgery_patient_token', qToken);
}

bootstrapApplication(AppComponent, appConfig)
  .catch((err) => console.error(err));
