import { AssistantPage } from './pages/assistant/assistant.page';
import { Routes } from '@angular/router';
import { LoginPage } from './pages/login/login.page';
import { SchedulePage } from './pages/schedule/schedule.page';
import { PatientsPage } from './pages/patients/patients.page';
import { PatientDetailPage } from './pages/patient-detail/patient-detail.page';
import { StatsPage } from './pages/stats/stats.page';
import { EmergencyPage } from './pages/emergency/emergency.page';
import { MyCasesPage } from './pages/my-cases/my-cases.page';
import { NotificationsPage } from './pages/notifications/notifications.page';
import { VisitsPage } from './pages/visits/visits.page';
import { HandoverPage } from './pages/handover/handover.page';
import { authGuard } from './core/auth.guard';

export const routes: Routes = [
  { path: 'assistant', component: AssistantPage, canActivate: [authGuard] },
  { path: 'login', component: LoginPage },
  { path: '', component: SchedulePage, canActivate: [authGuard] },
  { path: 'schedule', component: SchedulePage, canActivate: [authGuard] },
  { path: 'patients', component: PatientsPage, canActivate: [authGuard] },
  { path: 'patients/:operId', component: PatientDetailPage, canActivate: [authGuard] },
  { path: 'stats', component: StatsPage, canActivate: [authGuard] },
  { path: 'emergency', component: EmergencyPage, canActivate: [authGuard] },
  { path: 'my-cases', component: MyCasesPage, canActivate: [authGuard] },
  { path: 'notifications', component: NotificationsPage, canActivate: [authGuard] },
  { path: 'visits', component: VisitsPage, canActivate: [authGuard] },
  { path: 'handover', component: HandoverPage, canActivate: [authGuard] },
  { path: '**', redirectTo: '' },
];
