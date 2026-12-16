import { Alert } from '../core/api';
import { rail } from './rail';

const alert = (price: number) => ({ id: price, price }) as Alert;

describe('rail', () => {
  it('puts higher alerts to the right of the current price and lower ones to the left', () => {
    const [above, below] = rail(100, [alert(105), alert(98)]);
    expect(above.position).toBeGreaterThan(50);
    expect(below.position).toBeLessThan(50);
    expect(above.position - 50).toBeCloseTo(2.5 * (50 - below.position));
  });

  it('meets the centre exactly when the price reaches the alert', () => {
    expect(rail(105, [alert(105)])[0].position).toBe(50);
  });

  it('keeps far alerts at the edge instead of squeezing the near ones together', () => {
    const [near, far] = rail(100, [alert(103), alert(300)]);
    expect(far.position).toBe(100);
    expect(near.position).toBeGreaterThan(60);
  });
});
