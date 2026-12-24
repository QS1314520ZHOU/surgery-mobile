import { HttpInterceptorFn } from '@angular/common/http';
import { TokenService } from './token.service';
import { inject } from '@angular/core';

export const tokenInterceptor: HttpInterceptorFn = (req, next) => {
  const token = inject(TokenService).token;
  if (token) {
    req = req.clone({ setHeaders: { 'X-Token': token } });
  }
  return next(req);
};
