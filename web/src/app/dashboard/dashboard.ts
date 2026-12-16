import { CurrencyPipe, DatePipe } from '@angular/common';
import { Component, DestroyRef, computed, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { exhaustMap, interval, merge } from 'rxjs';
import { Alert, Api, Firing, Watchlist, messageFrom } from '../core/api';
import { Live } from '../core/live';
import { Session } from '../core/session';
import { AlertForm } from './alert-form';
import { PriceRail } from './price-rail';

const HISTORY_SHOWN = 50;

@Component({
  selector: 'app-dashboard',
  imports: [AlertForm, CurrencyPipe, DatePipe, PriceRail, ReactiveFormsModule],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.css',
})
export class Dashboard {
  private readonly api = inject(Api);
  protected readonly live = inject(Live);
  protected readonly session = inject(Session);

  protected readonly watchlists = signal<Watchlist[] | null>(null);
  protected readonly alerts = signal<Alert[]>([]);
  protected readonly history = signal<Firing[]>([]);
  protected readonly announcement = signal<Firing | null>(null);
  protected readonly error = signal<string | null>(null);
  /** The symbol sent to the alert form. An object, so picking the same one again counts as a change. */
  protected readonly picked = signal({ symbol: '' });

  private readonly selectedId = signal<number | null>(null);
  protected readonly selected = computed(
    () => this.watchlists()?.find((w) => w.id === this.selectedId()) ?? this.watchlists()?.[0],
  );

  protected readonly newList = new FormControl('', { nonNullable: true });
  protected readonly newSymbol = new FormControl('', { nonNullable: true });

  constructor() {
    this.live.start();
    inject(DestroyRef).onDestroy(() => this.live.stop());

    effect(() => {
      const watched = this.watchlists()?.flatMap((w) => w.symbols) ?? [];
      this.live.follow([...watched, ...this.alerts().map((a) => a.symbol)]);
    });

    this.api.watchlists().subscribe({
      next: (lists) => {
        this.live.seed(lists.flatMap((w) => w.quotes));
        this.watchlists.set(lists);
      },
      error: (e: unknown) => this.error.set(messageFrom(e)),
    });

    this.live.fired$.pipe(takeUntilDestroyed()).subscribe((firing) => {
      this.remember([firing]);
      this.announcement.set(firing);
    });
    this.live.connected$
      .pipe(
        exhaustMap(() => this.api.history()),
        takeUntilDestroyed(),
      )
      .subscribe((firings) => this.remember(firings));

    // Firing is pushed but arming again is not, so the alerts are also read every few seconds.
    this.loadAlerts();
    merge(this.live.fired$, interval(10_000))
      .pipe(takeUntilDestroyed())
      .subscribe(() => this.loadAlerts());
  }

  protected alertsOn(symbol: string): Alert[] {
    return this.alerts().filter((a) => a.symbol === symbol);
  }

  protected select(id: number): void {
    this.selectedId.set(id);
  }

  protected createList(): void {
    const name = this.newList.value.trim();
    if (!name) return;
    this.api.createWatchlist(name).subscribe({
      next: (list) => {
        this.error.set(null);
        this.newList.reset();
        this.watchlists.update((all) => [...(all ?? []), list]);
        this.selectedId.set(list.id);
      },
      error: (e: unknown) => this.error.set(messageFrom(e)),
    });
  }

  protected deleteList(list: Watchlist): void {
    this.api.deleteWatchlist(list.id).subscribe({
      next: () => this.watchlists.update((all) => all!.filter((w) => w.id !== list.id)),
      error: (e: unknown) => this.error.set(messageFrom(e)),
    });
  }

  protected addSymbol(list: Watchlist): void {
    const symbol = this.newSymbol.value.trim().toUpperCase();
    if (!symbol) return;
    this.api.addSymbol(list.id, symbol).subscribe({
      next: (changed) => {
        this.newSymbol.reset();
        this.replace(changed);
      },
      error: (e: unknown) => this.error.set(messageFrom(e)),
    });
  }

  protected removeSymbol(list: Watchlist, symbol: string): void {
    this.api.removeSymbol(list.id, symbol).subscribe({
      next: (changed) => this.replace(changed),
      error: (e: unknown) => this.error.set(messageFrom(e)),
    });
  }

  protected onCreated(alert: Alert): void {
    this.alerts.update((all) => [...all, alert]);
  }

  protected deleteAlert(alert: Alert): void {
    this.api.deleteAlert(alert.id).subscribe({
      next: () => this.alerts.update((all) => all.filter((a) => a.id !== alert.id)),
      error: (e: unknown) => this.error.set(messageFrom(e)),
    });
  }

  private replace(list: Watchlist): void {
    this.error.set(null);
    this.live.seed(list.quotes);
    this.watchlists.update((all) => all!.map((w) => (w.id === list.id ? list : w)));
  }

  private loadAlerts(): void {
    this.api.alerts().subscribe({
      next: (alerts) => this.alerts.set(alerts),
      error: (e: unknown) => this.error.set(messageFrom(e)),
    });
  }

  /** Firings arrive from the socket and from the history, sometimes both. */
  private remember(firings: Firing[]): void {
    this.history.update((known) => {
      const all = new Map([...known, ...firings].map((f) => [f.eventId, f]));
      return [...all.values()]
        .sort((a, b) => Date.parse(b.tradedAt) - Date.parse(a.tradedAt))
        .slice(0, HISTORY_SHOWN);
    });
  }
}
