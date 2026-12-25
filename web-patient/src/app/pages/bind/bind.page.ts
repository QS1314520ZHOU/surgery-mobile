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
  smsSending = false;

  sendSms(): void {
    if (this.smsSending || this.loading) return;
    this.error = '';
    if (!this.visitID.trim() || !this.name.trim()) {
      this.error = '请先填写住院号和姓名';
      return;
    }
    this.smsSending = true;
    this.api.sendSms({ visitID: this.visitID.trim(), name: this.name.trim() }).subscribe({
      next: (res) => {
        this.smsSending = false;
        if (res.code === 0) {
          this.demoCode = res.data.demoCode;
          this.smsCode = res.data.demoCode;
        } else {
          this.error = res.message;
        }
      },
      error: () => {
        this.smsSending = false;
        this.error = '发送失败，请检查后端服务';
      },
    });
  }

  submit(): void {
    this.error = '';
    if (!this.visitID.trim() || !this.name.trim()) {
      this.error = '请输入住院号和姓名';
      return;
    }
    this.loading = true;
    this.api
      .bind({
        visitID: this.visitID.trim(),
        name: this.name.trim(),
        idCardLast4: this.idCardLast4.trim() || undefined,
        smsCode: this.smsCode.trim() || undefined,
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
