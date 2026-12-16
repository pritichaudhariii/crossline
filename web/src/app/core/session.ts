import { HttpClient, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, tap, throwError } from 'rxjs';

interface Stored {
  token: string;
  expiresAt: string;
}

const KEY = 'crossline.session';

@Injectable({ providedIn: 'root' })
export class Session {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly stored = signal<Stored | null>(read());

  readonly token = computed(() => this.stored()?.token ?? null);

  login = (email: string, password: string) => this.start('/api/auth/login', email, password);
  register = (email: string, password: string) => this.start('/api/auth/register', email, password);

  end(): void {
    localStorage.removeItem(KEY);
    this.stored.set(null);
    void this.router.navigateByUrl('/login');
  }

  private start(path: string, email: string, password: string) {
    return this.http.post<Stored>(path, { email, password }).pipe(
      tap((session) => {
        localStorage.setItem(KEY, JSON.stringify(session));
        this.stored.set(session);
      }),
    );
  }
}

function read(): Stored | null {
  try {
    const stored = JSON.parse(localStorage.getItem(KEY) ?? 'null') as Stored | null;
    return stored && Date.parse(stored.expiresAt) > Date.now() ? stored : null;
  } catch {
    return null;
  }
}

/** Adds the token, and signs out when the server no longer accepts it. */
export const bearerToken: HttpInterceptorFn = (request, next) => {
  if (request.url.startsWith('/api/auth/')) return next(request);
  // Session needs HttpClient, so it is looked up per request and not when the client is built.
  const session = inject(Session);
  const token = session.token();
  const signed = token
    ? request.clone({ setHeaders: { Authorization: `Bearer ${token}` } })
    : request;
  return next(signed).pipe(
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse && error.status === 401) session.end();
      return throwError(() => error);
    }),
  );
};

export const signedIn: CanActivateFn = () =>
  inject(Session).token() !== null || inject(Router).parseUrl('/login');

export const signedOut: CanActivateFn = () =>
  inject(Session).token() === null || inject(Router).parseUrl('/');
