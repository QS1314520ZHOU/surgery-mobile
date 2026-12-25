import { HttpErrorResponse, HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { TokenService } from './token.service';
import { UnreadService } from './unread.service';
import { PageCacheService } from './page-cache.service';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { TimeoutError, catchError, defer, map, retry, throwError, timeout, timer } from 'rxjs';
import { formatTextValue } from './format.pipe';

/** 弱网保护：GET 15 秒超时，网络错误/5xx/超时自动重试一次；POST 不重试，防重复提交。 */
const GET_TIMEOUT_MS = 15000;
const GET_RETRY_DELAY_MS = 800;

export const tokenInterceptor: HttpInterceptorFn = (req, next) => {
  const tokens = inject(TokenService);
  const unread = inject(UnreadService);
  const pageCache = inject(PageCacheService);
  const router = inject(Router);
  const token = tokens.token;
  // 家属只读接口免登录：不附带患者 token，避免把患者凭证带到分享页请求里。
  const isFamilyPublic = /(^|\/)api\/family\//.test(req.url);
  if (token && !isFamilyPublic) req = req.clone({ setHeaders: { 'X-Token': token } });

  const isAuthEntry = req.url.includes('/api/patient/bind') || req.url.includes('/api/patient/sms/');
  const handle401 = () => {
    // 家属分享页与公开接口的失效状态由页面自行展示，绝不能踢去患者绑定页。
    if (isAuthEntry || isFamilyPublic || router.url.startsWith('/family/')) return;
    pageCache.clear();
    tokens.clear();
    unread.clear();
    if (!router.url.startsWith('/bind')) void router.navigateByUrl('/bind');
  };

  // defer 保证重试时重新发起请求，而不是复用已失败的流。
  let request$ = defer(() => next(req));
  if (req.method === 'GET') {
    request$ = request$.pipe(
      timeout(GET_TIMEOUT_MS),
      retry({
        count: 1,
        // 仅网络错误（status 0）/5xx/超时重试；4xx（含 401）直接抛错，
        // 避免无意义请求与鉴权副作用。
        delay: (err: unknown) => {
          const retryable = err instanceof TimeoutError
            || (err instanceof HttpErrorResponse && (err.status === 0 || err.status >= 500));
          return retryable ? timer(GET_RETRY_DELAY_MS) : throwError(() => err);
        }
      })
    );
  }

  return request$.pipe(
    map(event => {
      if (event instanceof HttpResponse) {
        const body = event.body as { code?: number; message?: unknown } | null;
        if (body && body.code === 401) handle401();
        // 后端 message 会直接展示给患者：内嵌 ISO 时间串统一换本地格式，不直出
        if (body && typeof body.message === 'string' && body.message) {
          return event.clone({ body: { ...body, message: formatTextValue(body.message) } });
        }
      }
      return event;
    }),
    catchError((err: unknown) => {
      if (err instanceof HttpErrorResponse) {
        if (err.status === 401) handle401();
        const body = err.error as { message?: unknown } | null;
        if (body && typeof body.message === 'string' && body.message) {
          return throwError(() => new HttpErrorResponse({
            error: { ...body, message: formatTextValue(body.message) },
            headers: err.headers, status: err.status, statusText: err.statusText, url: err.url ?? undefined,
          }));
        }
      }
      return throwError(() => err);
    })
  );
};
