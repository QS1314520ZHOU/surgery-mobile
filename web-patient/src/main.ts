import { bootstrapApplication } from '@angular/platform-browser';
import { appConfig } from './app/app.config';
import { AppComponent } from './app/app.component';

// 会话 token 只由绑定流程写入 localStorage；不接受 URL 参数注入，
// 避免 token 进入浏览器历史/日志/Referer 或被链接直接冒用。
bootstrapApplication(AppComponent, appConfig)
  .catch((err) => console.error(err));
