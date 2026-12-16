import { Alert } from '../core/api';

export interface Tick {
  alert: Alert;
  /** 0 to 100, from left to right. The current price is always at 50. */
  position: number;
}

const NARROWEST = 0.01;
const WIDEST = 0.12;

/**
 * Places alerts on a line with the current price fixed in the middle, so a threshold drifts toward
 * the centre as the price nears it. The scale is wide enough for the furthest alert, up to 12% away;
 * anything beyond that sits at the edge.
 */
export function rail(price: number, alerts: Alert[]): Tick[] {
  const distances = alerts.map((a) => a.price / price - 1);
  const furthest = Math.max(0, ...distances.map(Math.abs));
  const span = Math.min(WIDEST, Math.max(NARROWEST, furthest * 1.15));
  return alerts.map((alert, i) => ({
    alert,
    position: 50 + 50 * Math.max(-1, Math.min(1, distances[i] / span)),
  }));
}
