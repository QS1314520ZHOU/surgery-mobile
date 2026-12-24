import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { TokenService } from './token.service';

export const authGuard: CanActivateFn = () => {
  if (inject(TokenService).token) return true;
  return inject(Router).createUrlTree(['/login']);
};
