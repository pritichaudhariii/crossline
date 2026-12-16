import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Alert } from '../core/api';
import { AlertForm } from './alert-form';

describe('AlertForm', () => {
  let fixture: ComponentFixture<AlertForm>;
  let http: HttpTestingController;
  let page: HTMLElement;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(AlertForm);
    page = fixture.nativeElement as HTMLElement;
    http.expectOne('/api/me').flush({ email: 'a@example.com', phone: null });
    await fixture.whenStable();
  });

  afterEach(() => http.verify());

  function type(name: string, value: string): void {
    const input = page.querySelector<HTMLInputElement>(`[formControlName=${name}]`)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
  }

  function choose(selector: string): void {
    page.querySelector<HTMLInputElement>(selector)!.click();
  }

  async function submit(): Promise<void> {
    page.querySelector('form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
  }

  it('sends a price alert', async () => {
    const created: Alert[] = [];
    fixture.componentInstance.created.subscribe((a) => created.push(a));
    type('symbol', ' aapl ');
    type('value', '187.5');
    await submit();
    const request = http.expectOne('/api/alerts');
    expect(request.request.body).toEqual({
      symbol: 'AAPL',
      direction: 'ABOVE',
      price: 187.5,
      notifyEmail: false,
      notifySms: false,
    });
    request.flush({ id: 1 });
    expect(created).toHaveLength(1);
  });

  it('sends a percent move, which may be negative', async () => {
    type('symbol', 'MSFT');
    choose('[value=MOVE]');
    type('value', '-5');
    await submit();
    expect(http.expectOne('/api/alerts').request.body).toMatchObject({ percentMove: -5 });
  });

  it('saves the phone number before an alert that needs it', async () => {
    type('symbol', 'MSFT');
    type('value', '400');
    choose('[formControlName=notifySms]');
    await fixture.whenStable();
    type('phone', '+14155550100');
    await submit();
    http.expectNone('/api/alerts');
    http.expectOne('/api/me/phone').flush({ email: 'a@example.com', phone: '+14155550100' });
    expect(http.expectOne('/api/alerts').request.body).toMatchObject({ notifySms: true });
  });

  it('explains what is missing instead of sending it', async () => {
    type('symbol', 'AAPL');
    await submit();
    expect(page.querySelector('[role=alert]')?.textContent).toContain('Enter a price above zero');
  });
});
