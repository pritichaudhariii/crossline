import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';

export type Direction = 'ABOVE' | 'BELOW';

export interface Quote {
  symbol: string;
  price: number;
  tradedAt: string;
}

export interface Watchlist {
  id: number;
  name: string;
  symbols: string[];
  quotes: Quote[];
}

export interface Alert {
  id: number;
  symbol: string;
  direction: Direction;
  price: number;
  rearmPrice: number;
  percentMove: number | null;
  referencePrice: number | null;
  armed: boolean;
  firings: number;
  lastFiredAt: string | null;
  notifyEmail: boolean;
  notifySms: boolean;
}

export interface NewAlert {
  symbol: string;
  direction?: Direction;
  price?: number;
  percentMove?: number;
  notifyEmail: boolean;
  notifySms: boolean;
}

export interface Firing {
  eventId: string;
  alertId: number;
  symbol: string;
  direction: Direction;
  threshold: number;
  price: number;
  tradedAt: string;
}

export interface Profile {
  email: string;
  phone: string | null;
}

@Injectable({ providedIn: 'root' })
export class Api {
  private readonly http = inject(HttpClient);

  me = () => this.http.get<Profile>('/api/me');
  setPhone = (phone: string) => this.http.put<Profile>('/api/me/phone', { phone });

  watchlists = () => this.http.get<Watchlist[]>('/api/watchlists');
  createWatchlist = (name: string) => this.http.post<Watchlist>('/api/watchlists', { name });
  deleteWatchlist = (id: number) => this.http.delete<void>(`/api/watchlists/${id}`);
  addSymbol = (id: number, symbol: string) =>
    this.http.put<Watchlist>(`/api/watchlists/${id}/symbols/${encodeURIComponent(symbol)}`, null);
  removeSymbol = (id: number, symbol: string) =>
    this.http.delete<Watchlist>(`/api/watchlists/${id}/symbols/${encodeURIComponent(symbol)}`);

  alerts = () => this.http.get<Alert[]>('/api/alerts');
  createAlert = (alert: NewAlert) => this.http.post<Alert>('/api/alerts', alert);
  deleteAlert = (id: number) => this.http.delete<void>(`/api/alerts/${id}`);
  history = () => this.http.get<Firing[]>('/api/alerts/history');
}

/** The server's explanation if it sent one, otherwise something a person can act on. */
export function messageFrom(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    if (error.status === 0) return 'Cannot reach the server. Check your connection and try again.';
    const detail: unknown = error.error?.detail;
    if (typeof detail === 'string' && error.status !== 400) return detail;
    if (error.status === 400) return 'Some of the values are not valid. Check them and try again.';
  }
  return 'Something went wrong. Try again.';
}
