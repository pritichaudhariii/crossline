import { Injectable, inject, signal } from '@angular/core';
import { Client, StompSubscription } from '@stomp/stompjs';
import { Subject } from 'rxjs';
import { Firing, Quote } from './api';
import { Session } from './session';

/** The WebSocket: last prices of the followed symbols, and the user's alerts as they fire. */
@Injectable({ providedIn: 'root' })
export class Live {
  private readonly session = inject(Session);
  private readonly subscriptions = new Map<string, StompSubscription>();
  private readonly firedEvents = new Subject<Firing>();
  private readonly connections = new Subject<void>();
  private wanted = new Set<string>();
  private client: Client | null = null;

  readonly quotes = signal<Readonly<Record<string, Quote>>>({});
  readonly connected = signal(false);
  readonly fired$ = this.firedEvents.asObservable();
  /** Emits on every connection. Anything that fired while offline has to be read from the history. */
  readonly connected$ = this.connections.asObservable();

  start(): void {
    const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
    const client = new Client({
      brokerURL: `${scheme}://${location.host}/ws`,
      connectHeaders: { Authorization: `Bearer ${this.session.token()}` },
      reconnectDelay: 2000,
      onConnect: () => {
        this.subscriptions.clear();
        client.subscribe('/user/queue/alerts', (message) =>
          this.firedEvents.next(JSON.parse(message.body) as Firing),
        );
        this.sync();
        this.connected.set(true);
        this.connections.next();
      },
      onWebSocketClose: () => this.connected.set(false),
    });
    this.client = client;
    client.activate();
  }

  stop(): void {
    void this.client?.deactivate();
    this.client = null;
    this.subscriptions.clear();
    this.connected.set(false);
    this.quotes.set({});
  }

  follow(symbols: Iterable<string>): void {
    this.wanted = new Set(symbols);
    if (this.client?.connected) this.sync();
  }

  /** Prices the REST API returned. A newer one from the socket is kept. */
  seed(quotes: Quote[]): void {
    for (const quote of quotes) this.accept(quote);
  }

  private sync(): void {
    for (const [symbol, subscription] of this.subscriptions) {
      if (this.wanted.has(symbol)) continue;
      subscription.unsubscribe();
      this.subscriptions.delete(symbol);
    }
    for (const symbol of this.wanted) {
      if (this.subscriptions.has(symbol)) continue;
      const subscription = this.client!.subscribe(`/topic/quotes/${symbol}`, (message) =>
        this.accept(JSON.parse(message.body) as Quote),
      );
      this.subscriptions.set(symbol, subscription);
    }
  }

  private accept(quote: Quote): void {
    this.quotes.update((all) => {
      const known = all[quote.symbol];
      return known && Date.parse(known.tradedAt) > Date.parse(quote.tradedAt)
        ? all
        : { ...all, [quote.symbol]: quote };
    });
  }
}
