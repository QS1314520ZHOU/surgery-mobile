import { HttpErrorResponse, HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { TokenService } from './token.service';
import { UnreadService } from './unread.service';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, tap, throwError } from 'rxjs';

export const tokenInterceptor: HttpInterceptorFn = (req, next) => {
  const tokens = inject(TokenService);
  const unread = inject(UnreadService);
  const router = inject(Router);
  const token = tokens.token;
  // 家属只读接口免登录：不附带患者 token，避免把患者凭证带到分享页请求里。
  const isFamilyPublic = /(^|\/)api\/family\//.test(req.url);
  if (token && !isFamilyPublic) req = req.clone({ setHeaders: { 'X-Token': token } });

  const isAuthEntry = req.url.includes('/api/patient/bind') || req.url.includes('/api/patient/sms/');
  const handle401 = () => {
    // 家属分享页与公开接口的失效状态由页面自行展示，绝不能踢去患者绑定页。
    if (isAuthEntry || isFamilyPublic || router.url.startsWith('/family/')) return;
    tokens.clear();
    unread.clear();
    if (!router.url.startsWith('/bind')) void router.navigateByUrl('/bind');
  };

  return next(req).pipe(
    tap(event => {
      if (event instanceof HttpResponse) {
        const body = event.body as { code?: number } | null;
        if (body && body.code === 401) handle401();
      }
    }),
    catchError((err: unknown) => {
      if (err instanceof HttpErrorResponse && err.status === 401) handle401();
      return throwError(() => err);
    })
  );
};
