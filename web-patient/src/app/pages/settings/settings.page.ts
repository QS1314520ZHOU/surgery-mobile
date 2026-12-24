import { Component, OnInit, inject } from '@angular/core';
import { RouterLink, RouterLinkActive, Router } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { TokenService } from '../../core/token.service';

interface Profile {
  name?: string;
  visitID?: string;
  patientID?: string;
  boundAt?: string;
  surgeryCount?: number;
}

@Component({
  selector: 'app-settings',
  imports: [RouterLink, RouterLinkActive],
  templateUrl: './settings.page.html',
  styleUrl: './settings.page.scss',
})
export class SettingsPage implements OnInit {
  private http = inject(HttpClient);
  private tokens = inject(TokenService);
  private router = inject(Router);

  profile: Profile | null = null;
  msg = '';

  ngOnInit(): void {
    this.http
      .get<{ code: number; data: Profile }>('/api/patient/profile', {
        headers: { 'X-Token': this.tokens.token || '' },
      })
      .subscribe({
        next: (res) => {
          if (res.code === 0) this.profile = res.data;
        },
      });
  }

  unbind(): void {
    this.http
      .post<{ code: number }>('/api/patient/unbind', {}, {
        headers: { 'X-Token': this.tokens.token || '' },
      })
      .subscribe({
        next: () => {
          this.tokens.clear();
          this.router.navigateByUrl('/bind');
        },
        error: () => (this.msg = '解绑失败，请重试'),
      });
  }
}
