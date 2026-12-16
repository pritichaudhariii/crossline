import { Component, inject, input, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { messageFrom } from '../core/api';
import { Session } from '../core/session';

@Component({
  selector: 'app-sign-in',
  imports: [ReactiveFormsModule, RouterLink],
  templateUrl: './sign-in.html',
  styleUrl: './sign-in.css',
})
export class SignIn {
  private readonly session = inject(Session);
  private readonly router = inject(Router);

  /** From the route data: whether to create an account or sign in to one. */
  readonly register = input(false);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = inject(NonNullableFormBuilder).group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', [Validators.required]],
  });

  protected submit(): void {
    const { email, password } = this.form.getRawValue();
    if (this.form.controls.email.invalid) return this.error.set('Enter your email address.');
    if (this.register() && password.length < 10) {
      return this.error.set('Choose a password of at least 10 characters.');
    }
    if (!password) return this.error.set('Enter your password.');
    this.error.set(null);
    this.busy.set(true);
    const request = this.register()
      ? this.session.register(email, password)
      : this.session.login(email, password);
    request.subscribe({
      next: () => void this.router.navigateByUrl('/'),
      error: (e: unknown) => {
        this.error.set(messageFrom(e));
        this.busy.set(false);
      },
    });
  }
}
