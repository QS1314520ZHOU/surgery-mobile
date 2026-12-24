import { Routes } from '@angular/router';
import { authGuard } from './core/auth.guard';

// 路由懒加载：各页面独立 chunk，共享组件（bottom-nav/icon/api）由打包器抽公共 chunk，
// 不会随每个页面重复打包。路径与守卫与此前一致。
export const routes: Routes = [
  { path: 'assistant', loadComponent: () => import('./pages/assistant/assistant.page').then(m => m.AssistantPage), canActivate: [authGuard] },
  { path: 'bind', loadComponent: () => import('./pages/bind/bind.page').then(m => m.BindPage) },
  { path: '', loadComponent: () => import('./pages/home/home.page').then(m => m.HomePage), canActivate: [authGuard] },
  { path: 'surgeries', loadComponent: () => import('./pages/surgeries/surgeries.page').then(m => m.SurgeriesPage), canActivate: [authGuard] },
  { path: 'progress/:operId', loadComponent: () => import('./pages/progress/progress.page').then(m => m.ProgressPage), canActivate: [authGuard] },
  { path: 'consult/:operId', loadComponent: () => import('./pages/consult/consult.page').then(m => m.ConsultPage), canActivate: [authGuard] },
  { path: 'waiting/:operId', loadComponent: () => import('./pages/waiting/waiting.page').then(m => m.WaitingPage), canActivate: [authGuard] },
  { path: 'survey', loadComponent: () => import('./pages/survey/survey.page').then(m => m.SurveyPage), canActivate: [authGuard] },
  { path: 'education', loadComponent: () => import('./pages/education/education.page').then(m => m.EducationPage), canActivate: [authGuard] },
  { path: 'messages', loadComponent: () => import('./pages/messages/messages.page').then(m => m.MessagesPage), canActivate: [authGuard] },
  { path: 'settings', loadComponent: () => import('./pages/settings/settings.page').then(m => m.SettingsPage), canActivate: [authGuard] },
  { path: 'family-shares', loadComponent: () => import('./pages/family-shares/family-shares.page').then(m => m.FamilySharesPage), canActivate: [authGuard] },
  { path: 'preop-questionnaire', loadComponent: () => import('./pages/preop-questionnaire/preop-questionnaire.page').then(m => m.PreopQuestionnairePage), canActivate: [authGuard] },
  { path: 'rehab-diary', loadComponent: () => import('./pages/rehab-diary/rehab-diary.page').then(m => m.RehabDiaryPage), canActivate: [authGuard] },
  { path: 'consult-messages', loadComponent: () => import('./pages/consult-messages/consult-messages.page').then(m => m.ConsultMessagesPage), canActivate: [authGuard] },
  // 家属只读分享页：凭分享 token 访问，不要求患者登录。
  { path: 'family/:token', loadComponent: () => import('./pages/family/family.page').then(m => m.FamilyPage) },
  { path: '**', redirectTo: '' },
];
