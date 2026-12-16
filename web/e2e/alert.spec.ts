import { expect, test } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const LOCALSTACK = process.env['LOCALSTACK_URL'] ?? 'http://localhost:4566';

interface SentEmail {
  Destination: { ToAddresses: string[] };
  Subject: string;
}

test('an alert fires in the browser, lands in the history and is emailed once', async ({
  page,
  request,
}) => {
  const email = `${randomUUID()}@example.com`;
  await page.goto('/');
  await page.getByRole('link', { name: 'Create an account' }).click();
  // The sign-in page has an Email field too, so wait until it is gone.
  await expect(page.getByRole('heading', { name: 'Create an account' })).toBeVisible();
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(randomUUID());
  await page.getByRole('button', { name: 'Create account' }).click();
  await expect(page.getByText('Live', { exact: true })).toBeVisible();

  await page.getByLabel('Name of the new watchlist').fill('Chips');
  await page.getByRole('button', { name: 'Create', exact: true }).click();
  await page.getByLabel('Symbol to add').fill('nvda');
  await page.getByRole('button', { name: 'Add symbol' }).click();
  const row = page.getByRole('listitem').filter({ hasText: 'Set alert on NVDA' });
  await expect(row).toContainText(/\$\d+\.\d\d/);

  // The simulated price wanders by more than this within seconds.
  await row.getByRole('button', { name: 'Set alert on NVDA' }).click();
  await page.getByText('Moves by %').click();
  await page.getByLabel('Percent from the last trade').fill('0.05');
  await page.getByLabel('Email me').check();
  await page.getByRole('button', { name: 'Set alert', exact: true }).click();
  await expect(page.getByRole('region', { name: 'Alerts' })).toContainText('NVDA rises to');

  await expect(page.getByText(/NVDA rose to .* past\s+your alert/)).toBeVisible({
    timeout: 60_000,
  });
  const fired = page.getByRole('region', { name: 'Fired' });
  await expect(fired.getByText('NVDA')).not.toHaveCount(0);
  const deleteAlert = page.getByRole('button', { name: 'Delete alert on NVDA' });
  await deleteAlert.click();
  await expect(deleteAlert).toHaveCount(0);

  await page.reload();
  await expect(fired.getByText('NVDA')).not.toHaveCount(0);
  await page.waitForTimeout(2000);
  const firings = await fired.getByText('NVDA').count();

  // The Lambda runs in LocalStack and sends through its SES, which keeps what it was given.
  await expect
    .poll(
      async () => {
        const response = await request.get(`${LOCALSTACK}/_aws/ses`);
        const { messages } = (await response.json()) as { messages: SentEmail[] };
        return messages
          .filter((m) => m.Destination.ToAddresses.includes(email))
          .filter((m) => m.Subject.startsWith('NVDA rose to $')).length;
      },
      { timeout: 60_000, message: 'one email per firing' },
    )
    .toBe(firings);
});

test('signing out closes the door', async ({ page }) => {
  await page.goto('/register');
  await page.getByLabel('Email').fill(`${randomUUID()}@example.com`);
  await page.getByLabel('Password').fill(randomUUID());
  await page.getByRole('button', { name: 'Create account' }).click();
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page).toHaveURL(/\/login$/);
  await page.goto('/');
  await expect(page).toHaveURL(/\/login$/);
});
