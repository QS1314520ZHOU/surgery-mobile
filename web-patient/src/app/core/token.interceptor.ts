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
  if (token) req = req.clone({ setHeaders: { 'X-Token': token } });

  const isAuthEntry = req.url.includes('/api/patient/bind') || req.url.includes('/api/patient/sms/');
  const handle401 = () => {
    if (isAuthEntry) return;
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
