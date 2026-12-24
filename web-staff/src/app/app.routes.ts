import { Routes } from '@angular/router';
import { authGuard } from './core/auth.guard';

/** 全部页面路由懒加载（loadComponent），守卫不变，降低初始包体积。 */
export const routes: Routes = [
  {
    path: 'assistant',
    loadComponent: () =>
      import('./pages/assistant/assistant.page').then((m) => m.AssistantPage),
    canActivate: [authGuard],
  },
  {
    path: 'login',
    loadComponent: () => import('./pages/login/login.page').then((m) => m.LoginPage),
  },
  {
    path: '',
    loadComponent: () =>
      import('./pages/schedule/schedule.page').then((m) => m.SchedulePage),
    canActivate: [authGuard],
  },
  {
    path: 'schedule',
    loadComponent: () =>
      import('./pages/schedule/schedule.page').then((m) => m.SchedulePage),
    canActivate: [authGuard],
  },
  {
    path: 'patients',
    loadComponent: () =>
      import('./pages/patients/patients.page').then((m) => m.PatientsPage),
    canActivate: [authGuard],
  },
  {
    path: 'patients/:operId',
    loadComponent: () =>
      import('./pages/patient-detail/patient-detail.page').then(
        (m) => m.PatientDetailPage
      ),
    canActivate: [authGuard],
  },
  {
    path: 'stats',
    loadComponent: () => import('./pages/stats/stats.page').then((m) => m.StatsPage),
    canActivate: [authGuard],
  },
  {
    path: 'emergency',
    loadComponent: () =>
      import('./pages/emergency/emergency.page').then((m) => m.EmergencyPage),
    canActivate: [authGuard],
  },
  {
    path: 'my-cases',
    loadComponent: () =>
      import('./pages/my-cases/my-cases.page').then((m) => m.MyCasesPage),
    canActivate: [authGuard],
  },
  {
    path: 'notifications',
    loadComponent: () =>
      import('./pages/notifications/notifications.page').then(
        (m) => m.NotificationsPage
      ),
    canActivate: [authGuard],
  },
  {
    path: 'visits',
    loadComponent: () => import('./pages/visits/visits.page').then((m) => m.VisitsPage),
    canActivate: [authGuard],
  },
  {
    path: 'handover',
    loadComponent: () =>
      import('./pages/handover/handover.page').then((m) => m.HandoverPage),
    canActivate: [authGuard],
  },
  {
    path: 'consult-messages',
    loadComponent: () =>
      import('./pages/consult-messages/consult-messages.page').then(
        (m) => m.ConsultMessagesPage
      ),
    canActivate: [authGuard],
  },
  { path: '**', redirectTo: '' },
];
