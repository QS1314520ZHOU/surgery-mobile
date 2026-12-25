import { Component, OnDestroy, inject } from '@angular/core';
import { IconComponent } from '../../core/icon.component';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { TokenService } from '../../core/token.service';
import { PageCacheService } from '../../core/page-cache.service';

@Component({
  selector: 'app-bind',
  imports: [IconComponent, FormsModule],
  templateUrl: './bind.page.html',
  styleUrl: './bind.page.scss',
})
export class BindPage implements OnDestroy {
  private api = inject(ApiService);
  private tokens = inject(TokenService);
  private router = inject(Router);
  private pageCache = inject(PageCacheService);

  visitID = '';
  name = '';
  idCardLast4 = '';
  phone = '';
  smsCode = '';
  demoCode = '';
  smsHint = '';
  error = '';
  loading = false;
  smsSending = false;
  /** 验证码重发倒计时（秒），>0 时禁止重复发送。 */
  countdown = 0;
  private countdownTimer?: ReturnType<typeof setInterval>;

  ngOnDestroy(): void { this.stopCountdown(); }

  /** 验证码已填写时须为 6 位数字（必填与否保持现状：可不填）。 */
  get smsCodeValid(): boolean { return /^\d{6}$/.test(this.smsCode.trim()); }

  private startCountdown(seconds = 60): void {
    this.stopCountdown();
    this.countdown = seconds > 0 ? seconds : 60;
    this.countdownTimer = setInterval(() => {
      this.countdown--;
      if (this.countdown <= 0) this.stopCountdown();
    }, 1000);
  }

  private stopCountdown(): void {
    if (this.countdownTimer) clearInterval(this.countdownTimer);
    this.countdownTimer = undefined;
    this.countdown = 0;
  }

  sendSms(): void {
    if (this.smsSending || this.loading || this.countdown > 0) return;
    this.error = '';
    if (!this.visitID.trim() || !this.name.trim()) {
      this.error = '请先填写住院号和姓名';
      return;
    }
    if (!this.idCardValid) {
      this.error = '请输入身份证后四位（末位可为 X）';
      return;
    }
    if (!/^1[3-9]\d{9}$/.test(this.phone.trim())) {
      this.error = '请输入正确的手机号';
      return;
    }
    this.smsSending = true;
    this.api.sendSms({ visitID: this.visitID.trim(), name: this.name.trim(), idCardLast4: this.idCardLast4.trim(), phone: this.phone.trim() }).subscribe({
      next: (res) => {
        this.smsSending = false;
        if (res.code === 0) {
          // 真实短信通道不回演示码：不覆盖患者已填验证码，也不把 undefined 写进表单。
          this.demoCode = res.data.demoCode || '';
          if (this.demoCode) this.smsCode = this.demoCode;
          this.smsHint = this.demoCode ? '' : '验证码已发送至 ' + (res.data.maskedPhone || '您的手机');
          this.startCountdown(res.data.resendAfterSeconds || 60);
        } else {
          this.error = res.message;
        }
      },
      error: (err) => {
        this.smsSending = false;
        this.error = err?.error?.message || '发送失败，请检查后端服务';
      },
    });
  }

  get idCardValid(): boolean { return /^[0-9]{3}[0-9Xx]$/.test(this.idCardLast4.trim()); }

  submit(): void {
    if (this.loading || this.smsSending) return;
    this.error = '';
    if (!this.visitID.trim() || !this.name.trim()) {
      this.error = '请输入住院号和姓名';
      return;
    }
    if (!this.idCardValid) {
      this.error = '请输入身份证后四位（末位可为 X）';
      return;
    }
    if (this.smsCode.trim() && !/^1[3-9]\d{9}$/.test(this.phone.trim())) {
      this.error = '请输入接收验证码的手机号';
      return;
    }
    if (this.smsCode.trim() && !this.smsCodeValid) {
      this.error = '验证码须为 6 位数字';
      return;
    }
    this.loading = true;
    this.api
      .bind({
        visitID: this.visitID.trim(),
        name: this.name.trim(),
        idCardLast4: this.idCardLast4.trim(),
        phone: this.smsCode.trim() ? this.phone.trim() : undefined,
        smsCode: this.smsCode.trim() || undefined,
      })
      .subscribe({
        next: (res) => {
          this.loading = false;
          if (res.code === 0 && res.data?.token) {
            this.pageCache.clear();
            this.tokens.clear();
            this.tokens.token = res.data.token;
            this.router.navigateByUrl('/');
          } else {
            this.error = res.code === 0 ? '绑定未完成，请重试' : res.message;
          }
        },
        error: (err) => {
          this.loading = false;
          this.error = err?.error?.message || '绑定失败，请检查后端服务';
        },
      });
  }
}
