import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { IconComponent } from '../../core/icon.component';
import { ApiService } from '../../core/api.service';
import { TokenService } from '../../core/token.service';

@Component({
  selector: 'app-login',
  imports: [FormsModule, IconComponent],
  templateUrl: './login.page.html',
  styleUrl: './login.page.scss',
})
export class LoginPage {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private router = inject(Router);

  loginName = '';
  password = '';
  error = '';
  loading = false;

  submit(): void {
    this.error = '';
    if (!this.loginName.trim() || !this.password) {
      this.error = '请输入工号和密码';
      return;
    }
    this.loading = true;
    this.api.login(this.loginName, this.password).subscribe({
      next: (res) => {
        this.loading = false;
        if (res.code === 0) {
          this.tokens.token = res.data.token;
          this.tokens.user = res.data.user as never;
          this.router.navigateByUrl('/');
        } else {
          this.error = res.message;
        }
      },
      error: (err) => {
        this.loading = false;
        this.error = err?.error?.message || '登录失败，请检查后端服务';
      },
    });
  }
}
