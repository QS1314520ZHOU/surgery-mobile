import { AssistantPage } from './pages/assistant/assistant.page';
import { Routes } from '@angular/router';
import { BindPage } from './pages/bind/bind.page';
import { HomePage } from './pages/home/home.page';
import { ProgressPage } from './pages/progress/progress.page';
import { EducationPage } from './pages/education/education.page';
import { MessagesPage } from './pages/messages/messages.page';
import { ConsultPage } from './pages/consult/consult.page';
import { WaitingPage } from './pages/waiting/waiting.page';
import { SurveyPage } from './pages/survey/survey.page';
import { SettingsPage } from './pages/settings/settings.page';
import { SurgeriesPage } from './pages/surgeries/surgeries.page';
import { FamilySharesPage } from './pages/family-shares/family-shares.page';
import { FamilyPage } from './pages/family/family.page';
import { PreopQuestionnairePage } from './pages/preop-questionnaire/preop-questionnaire.page';
import { RehabDiaryPage } from './pages/rehab-diary/rehab-diary.page';
import { authGuard } from './core/auth.guard';

export const routes: Routes = [
  { path: 'assistant', component: AssistantPage, canActivate: [authGuard] },
  { path: 'bind', component: BindPage },
  { path: '', component: HomePage, canActivate: [authGuard] },
  { path: 'surgeries', component: SurgeriesPage, canActivate: [authGuard] },
  { path: 'progress/:operId', component: ProgressPage, canActivate: [authGuard] },
  { path: 'consult/:operId', component: ConsultPage, canActivate: [authGuard] },
  { path: 'waiting/:operId', component: WaitingPage, canActivate: [authGuard] },
  { path: 'survey', component: SurveyPage, canActivate: [authGuard] },
  { path: 'education', component: EducationPage, canActivate: [authGuard] },
  { path: 'messages', component: MessagesPage, canActivate: [authGuard] },
  { path: 'settings', component: SettingsPage, canActivate: [authGuard] },
  { path: 'family-shares', component: FamilySharesPage, canActivate: [authGuard] },
  { path: 'preop-questionnaire', component: PreopQuestionnairePage, canActivate: [authGuard] },
  { path: 'rehab-diary', component: RehabDiaryPage, canActivate: [authGuard] },
  // 家属只读分享页：凭分享 token 访问，不要求患者登录。
  { path: 'family/:token', component: FamilyPage },
  { path: '**', redirectTo: '' },
];
