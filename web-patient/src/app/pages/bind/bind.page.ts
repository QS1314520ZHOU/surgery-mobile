import { Component, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { TokenService } from '../../core/token.service';

@Component({
  selector: 'app-bind',
  imports: [IconComponent, FormsModule],
  templateUrl: './bind.page.html',
  styleUrl: './bind.page.scss',
})
export class BindPage {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private router = inject(Router);

  visitID = '';
  name = '';
  idCardLast4 = '';
  smsCode = '';
  demoCode = '';
  error = '';
  loading = false;

  sendSms(): void {
    this.error = '';
    if (!this.visitID || !this.name) {
      this.error = '请先填写住院号和姓名';
      return;
    }
    this.api.sendSms({ visitID: this.visitID, name: this.name }).subscribe({
      next: (res) => {
        if (res.code === 0) {
          this.demoCode = res.data.demoCode;
          this.smsCode = res.data.demoCode;
        } else {
          this.error = res.message;
        }
      },
      error: () => (this.error = '发送失败，请检查后端服务'),
    });
  }

  submit(): void {
    this.error = '';
    if (!this.visitID || !this.name) {
      this.error = '请输入住院号和姓名';
      return;
    }
    this.loading = true;
    this.api
      .bind({
        visitID: this.visitID,
        name: this.name,
        idCardLast4: this.idCardLast4 || undefined,
        smsCode: this.smsCode || undefined,
      })
      .subscribe({
        next: (res) => {
          this.loading = false;
          if (res.code === 0) {
            this.tokens.token = res.data.token;
            this.router.navigateByUrl('/');
          } else {
            this.error = res.message;
          }
        },
        error: (err) => {
          this.loading = false;
          this.error = err?.error?.message || '绑定失败，请检查后端服务';
        },
      });
  }
}
