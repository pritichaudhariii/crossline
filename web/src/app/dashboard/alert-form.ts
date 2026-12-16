import { CurrencyPipe } from '@angular/common';
import { Component, computed, effect, inject, input, output, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Observable, of, switchMap, tap } from 'rxjs';
import { Alert, Api, Direction, NewAlert, Profile, messageFrom } from '../core/api';
import { Live } from '../core/live';

@Component({
  selector: 'app-alert-form',
  imports: [CurrencyPipe, ReactiveFormsModule],
  templateUrl: './alert-form.html',
  styleUrl: './alert-form.css',
})
export class AlertForm {
  private readonly api = inject(Api);
  private readonly live = inject(Live);

  /** Set from outside when the user picks a symbol in the watchlist. */
  readonly picked = input({ symbol: '' });
  readonly created = output<Alert>();

  protected readonly profile = signal<Profile | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = inject(NonNullableFormBuilder).group({
    symbol: ['', [Validators.required, Validators.pattern(/^\s*[A-Za-z.]{1,8}\s*$/)]],
    kind: ['ABOVE' as Direction | 'MOVE'],
    value: [null as number | null, [Validators.required]],
    notifyEmail: [false],
    notifySms: [false],
    phone: [''],
  });

  private readonly typed = toSignal(this.form.controls.symbol.valueChanges, { initialValue: '' });
  protected readonly lastPrice = computed(
    () => this.live.quotes()[this.typed().trim().toUpperCase()]?.price ?? null,
  );

  constructor() {
    this.api.me().subscribe((profile) => {
      this.profile.set(profile);
      this.form.controls.phone.setValue(profile.phone ?? '');
    });
    effect(() => {
      const { symbol } = this.picked();
      if (symbol) this.form.controls.symbol.setValue(symbol);
    });
  }

  protected submit(): void {
    const form = this.form.getRawValue();
    if (this.form.controls.symbol.invalid) {
      return this.error.set('Enter a ticker symbol, such as AAPL.');
    }
    if (form.value === null || (form.kind === 'MOVE' ? form.value === 0 : form.value <= 0)) {
      return this.error.set(
        form.kind === 'MOVE' ? 'Enter a move, such as 5 or -5.' : 'Enter a price above zero.',
      );
    }
    const alert: NewAlert = {
      symbol: form.symbol.trim().toUpperCase(),
      notifyEmail: form.notifyEmail,
      notifySms: form.notifySms,
      ...(form.kind === 'MOVE'
        ? { percentMove: form.value }
        : { direction: form.kind, price: form.value }),
    };
    this.error.set(null);
    this.busy.set(true);
    this.savePhone(form.notifySms, form.phone.trim())
      .pipe(switchMap(() => this.api.createAlert(alert)))
      .subscribe({
        next: (saved) => {
          this.busy.set(false);
          this.form.controls.value.reset();
          this.created.emit(saved);
        },
        error: (e: unknown) => {
          this.busy.set(false);
          this.error.set(
            form.notifySms && this.profile()?.phone !== form.phone.trim()
              ? 'Enter the phone number in international format, such as +14155550100.'
              : messageFrom(e),
          );
        },
      });
  }

  private savePhone(needed: boolean, phone: string): Observable<unknown> {
    if (!needed || phone === this.profile()?.phone) return of(null);
    return this.api.setPhone(phone).pipe(tap((profile) => this.profile.set(profile)));
  }
}
