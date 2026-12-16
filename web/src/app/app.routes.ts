import { Routes } from '@angular/router';
import { signedIn, signedOut } from './core/session';

export const routes: Routes = [
  {
    path: '',
    canActivate: [signedIn],
    loadComponent: () => import('./dashboard/dashboard').then((m) => m.Dashboard),
  },
  {
    path: 'login',
    canActivate: [signedOut],
    data: { register: false },
    loadComponent: () => import('./sign-in/sign-in').then((m) => m.SignIn),
  },
  {
    path: 'register',
    canActivate: [signedOut],
    data: { register: true },
    loadComponent: () => import('./sign-in/sign-in').then((m) => m.SignIn),
  },
  { path: '**', redirectTo: '' },
];
