import { CurrencyPipe } from '@angular/common';
import { Component, computed, input } from '@angular/core';
import { Alert } from '../core/api';
import { rail } from './rail';

@Component({
  selector: 'app-price-rail',
  imports: [CurrencyPipe],
  template: `
    <div class="line"></div>
    <div class="now"></div>
    @for (tick of ticks(); track tick.alert.id) {
      <div
        class="tick"
        [class.waiting]="!tick.alert.armed"
        [style.left.%]="tick.position"
        [title]="
          (tick.alert.direction === 'ABOVE' ? 'Above ' : 'Below ') +
          (tick.alert.price | currency) +
          (tick.alert.armed ? '' : ', waiting')
        "
      ></div>
    }
  `,
  styles: `
    :host {
      position: relative;
      display: block;
      height: 1.6rem;
    }
    .line {
      position: absolute;
      inset: 50% 0 auto;
      border-top: 1px solid var(--rule);
    }
    .now {
      position: absolute;
      left: 50%;
      top: 50%;
      width: 9px;
      height: 9px;
      translate: -50% -50%;
      border-radius: 50%;
      background: var(--ink);
    }
    .tick {
      position: absolute;
      inset-block: 0.1rem;
      width: 3px;
      translate: -50% 0;
      border-radius: 2px;
      background: var(--line);
      transition: left 0.4s ease-out;
    }
    .tick.waiting {
      background: var(--wait);
      inset-block: 0.45rem;
    }
    @media (prefers-reduced-motion: reduce) {
      .tick {
        transition: none;
      }
    }
  `,
})
export class PriceRail {
  readonly price = input.required<number>();
  readonly alerts = input.required<Alert[]>();
  protected readonly ticks = computed(() => rail(this.price(), this.alerts()));
}
