import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { TokenService } from './token.service';

export const authGuard: CanActivateFn = () => {
  const token = inject(TokenService).token;
  if (token) return true;
  return inject(Router).createUrlTree(['/bind']);
};
