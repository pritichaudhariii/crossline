import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Session, bearerToken } from './session';

describe('Session', () => {
  const inAnHour = () => new Date(Date.now() + 3_600_000).toISOString();

  function setUp() {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'login', children: [] }]),
        provideHttpClient(withInterceptors([bearerToken])),
        provideHttpClientTesting(),
      ],
    });
    return {
      session: TestBed.inject(Session),
      client: TestBed.inject(HttpClient),
      http: TestBed.inject(HttpTestingController),
    };
  }

  beforeEach(() => localStorage.clear());

  it('signs requests once logged in', () => {
    const { session, client, http } = setUp();
    session.login('a@example.com', 'password-1').subscribe();
    http.expectOne('/api/auth/login').flush({ token: 'abc', expiresAt: inAnHour() });
    client.get('/api/alerts').subscribe();
    const { headers } = http.expectOne('/api/alerts').request;
    expect(headers.get('Authorization')).toBe('Bearer abc');
  });

  it('ends when the server rejects the token', () => {
    localStorage.setItem(
      'crossline.session',
      JSON.stringify({ token: 'old', expiresAt: inAnHour() }),
    );
    const { session, client, http } = setUp();
    expect(session.token()).toBe('old');
    client.get('/api/alerts').subscribe({ error: () => undefined });
    http.expectOne('/api/alerts').flush(null, { status: 401, statusText: 'Unauthorized' });
    expect(session.token()).toBeNull();
    expect(localStorage.getItem('crossline.session')).toBeNull();
  });

  it('ignores a stored session that has expired', () => {
    localStorage.setItem(
      'crossline.session',
      JSON.stringify({ token: 'old', expiresAt: '2020-01-01T00:00:00Z' }),
    );
    expect(setUp().session.token()).toBeNull();
  });
});
