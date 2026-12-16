# Crossline

[![CI](https://github.com/pritichaudhariii/crossline/actions/workflows/ci.yml/badge.svg)](https://github.com/pritichaudhariii/crossline/actions/workflows/ci.yml)

Price alerts for US equities, checked on every trade. You keep watchlists and set prices or percent moves in
the browser. When the market gets there, you hear about it once, in the app and by email or text.

![The dashboard: watchlist with alert levels around each price, the alerts, and the ones that fired](docs/dashboard.png)

Each line shows a stock's alerts around its current price, which is the dot. Blue alerts are armed. Amber ones
have fired and wait for the price to move back.

## How it works

```mermaid
flowchart LR
  feed[Market-data stream] --> eval[Evaluator<br/>one thread, sorted levels]
  ui[Angular app] <-->|REST, WebSocket| api[Spring Boot API]
  api -->|new and deleted alerts| eval
  eval --> pg[(PostgreSQL<br/>alerts and outbox)]
  pg --> sns{{SNS topic}}
  sns --> q1[SQS push] --> ui
  sns --> q2[SQS history] --> hist[(History)]
  sns -->|email or SMS chosen| q3[SQS notify] --> fn[Lambda] --> out[Email, SMS]
```

- **An alert fires once, not on every trade.** After firing it waits until the price has moved back past a band.
- **A fired alert survives a crash.** It is saved in the same transaction that disarms the alert, then published.
- **Redelivered messages are recognised.** SQS can deliver twice, so every firing has a fixed id that all consumers check.

[docs/DESIGN.md](docs/DESIGN.md) goes through the failure cases and the limits.

## Keeping up with the market

The first version compared every trade with every alert. I replayed a recorded Nasdaq day (19.3 million
trades, 2025-12-09) at ten times its speed against 100,000 alerts to see what that costs:

![Worst lag per minute: the full scan falls more than an hour behind, the other two stay around a few milliseconds](docs/lag.svg)

| p99 from the trade until the alert is | Decided | Saved | Sent to SNS | Capacity, trades per second |
|---|---:|---:|---:|---:|
| Full scan | 80 min, and only 27% of the day done | 80 min | 80 min | 893 |
| Grouped by symbol | 5.9 ms | 42 ms | 0.67 s | 534,145 |
| **Sorted levels (in use)** | **5.6 ms** | **39 ms** | **0.68 s** | **1,409,029** |

The full scan was too slow even for the live market. At normal speed it was 6 minutes behind within the
first half hour, where the sorted version had a p99 of 0.6 ms to decide, 6 ms to save and 51 ms to send.
SNS is simulated in these runs and answers after 20 ms.

Most of the gain comes from grouping alerts by symbol. Keeping each symbol's levels sorted in a `TreeMap`
more than doubles the capacity again.

After that, saving and sending were the slow part: at the open, thousands of alerts fire at once. Four
threads now save them, each alert always on the same one, and 20 requests go to SNS at a time instead of one.
For the opening half hour, on the same machines, that took the p99 from 113-258 ms to 49-172 ms for a
saved alert and from 29-46 seconds to under a second for a sent one.

[docs/RESULTS.md](docs/RESULTS.md) has every run, the conditions and what the numbers leave out.

## Run it

You need Docker. This starts everything, with AWS played by LocalStack and made-up prices:

```bash
docker compose up --build
```

Open http://localhost:8080 and create an account. Emails are not really sent; see what would have gone out at
http://localhost:4566/_aws/ses. The first build takes several minutes.

For **live prices**, get a free API key from [Alpaca](https://alpaca.markets) and start it with:

```bash
CROSSLINE_FEED=alpaca ALPACA_KEY_ID=... ALPACA_SECRET_KEY=... docker compose up --build
```

## Tests

```bash
./mvnw verify                          # needs Java 21 and Docker
cd web && npm ci && npm test
npm run e2e                            # with docker compose up; first: npx playwright install chromium
```

The browser test covers the whole path: it signs up, sets an alert, watches it fire, and checks that the
Lambda sent one email for it.

## Repeat the benchmark

```bash
./mvnw -DskipTests package
scripts/get-tape.sh day.tape           # streams 7.9 GB from Nasdaq, keeps only the trades
docker run -d -p 5432:5432 -e POSTGRES_USER=bench -e POSTGRES_PASSWORD=bench postgres:17-alpine
scripts/replay.sh --tape=day.tape --matcher=sorted --speed=10 --out=results/replay-sorted-1.json
```

The published runs come from the [Benchmark workflow](.github/workflows/benchmark.yml).

## On AWS

`infra/aws` describes one EC2 instance with the service, PostgreSQL and Caddy, plus the topic, queues, Lambda
and CloudWatch alarms.

```bash
./mvnw -DskipTests package
cd infra/aws && terraform init && terraform apply
```

What has been exercised: the messaging half (`infra/messaging`) is the same code the local setup applies, so
the browser test runs against it. The EC2 half passes `terraform validate` but has not been applied to an AWS
account, and the Alpaca client is tested against a local server that follows Alpaca's documentation.

## Layout

| | |
|---|---|
| `engine` | Alert rules, the three matchers, the evaluator thread. Plain Java |
| `service` | Spring Boot: API, live feed, outbox, queue consumers |
| `notifier` | The Lambda for email and SMS |
| `web` | Angular app and browser tests |
| `tape`, `bench` | Nasdaq ITCH decoder and the replay |
| `infra` | Terraform |

MIT License
