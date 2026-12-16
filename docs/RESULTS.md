# Results

<!-- Written by scripts/report.py from results/*.json. Do not edit by hand. -->

One recorded Nasdaq session, 2025-12-09 from 09:30 to 16:00: 19,335,598 trades, at most
754,275 in a minute. Against it, 100,000 made-up alerts on 5,479 symbols, up to
1,494 on one. Each row runs the service's own evaluator and database writer; only the matcher differs.

- **Decided** is the time from when a trade was due to the matcher firing the alert.
- **Saved** ends when the fired alert is committed in PostgreSQL. After that a crash cannot lose it.
- Both cover fired alerts only. **Furthest behind** is the worst lag of any trade.

Publishing to SNS is not included: the runs do not touch AWS.

## The whole session at 10x

![Worst lag per minute for each matcher](lag.svg)

| Matcher | Trades evaluated | Decided, p50 | Decided, p99 | Saved, p50 | Saved, p99 | Furthest behind |
|---|---:|---:|---:|---:|---:|---:|
| Full scan | 30%, then stopped | 19.1 min (15.1 min to 20.0 min) | 79.1 min (69.9 min to 80.9 min) | 19.1 min (15.1 min to 20.0 min) | 79.1 min (69.9 min to 80.9 min) | 80.8 min (71.8 min to 83.0 min) |
| Grouped by symbol | all | 0.011 ms (0.011 ms to 0.014 ms) | 5 ms (4.6 ms to 46 ms) | 1.3 ms (1.2 ms to 1.5 ms) | 270 ms (269 ms to 554 ms) | 49 ms (30 ms to 77 ms) |
| Sorted levels | all | 0.019 ms (0.014 ms to 0.019 ms) | 3.2 ms (2.7 ms to 3.5 ms) | 1.7 ms (1.2 ms to 1.9 ms) | 171 ms (96 ms to 219 ms) | 12 ms (11 ms to 47 ms) |

Median of 3 runs, each on a machine of its own, with the range in brackets. A run is stopped after 90 minutes;
the replay itself takes 39. The full scan's percentiles therefore describe only the part of the day it got
through, and would be worse if it had been left to finish.

## The first half hour at its original speed

| Matcher | Trades evaluated | Decided, p50 | Decided, p99 | Saved, p50 | Saved, p99 | Furthest behind |
|---|---:|---:|---:|---:|---:|---:|
| Full scan | all | 356 ms | 31.3 s | 357 ms | 31.3 s | 31.7 s |
| Grouped by symbol | all | 0.027 ms | 1.2 ms | 1.8 ms | 13 ms | 37 ms |
| Sorted levels | all | 0.032 ms | 0.79 ms | 2 ms | 18 ms | 5.8 ms |

The opening is the busiest stretch for alerts: 2,032,116 trades and 56,406 firings. One run each.
The alerts are placed using this half hour alone, so they are not the same ones as above.

## Capacity

Trades from 10:00 to 10:30, sent as fast as the matcher takes them. One run each.

| Matcher | Trades per second | Against the full scan |
|---|---:|---:|
| Full scan | 946 |  |
| Grouped by symbol | 425,283 | 450x |
| Sorted levels | 814,751 | 861x |

## Conditions

GitHub-hosted runners with 4 virtual CPUs, PostgreSQL 17 on the same machine, Java 21 with a 4 GB heap.
Runners do not all have the same processor; these runs saw:
AMD EPYC 7763 64-Core Processor; AMD EPYC 9V45 96-Core Processor; AMD EPYC 9V74 80-Core Processor; INTEL(R) XEON(R) PLATINUM 8573C; Intel(R) Xeon(R) 6975P-C.
Compare rows by their order of magnitude and not by a few percent.

Runs that finished the same tape fired exactly the same alerts, 112,720 over the whole session. The
report refuses to build if they differ.

Trades are those executed on Nasdaq itself, which is a part of the volume in US equities. The consolidated
feed is busier. The alerts are synthetic: see
[AlertPopulation](../bench/src/main/java/dev/crossline/bench/AlertPopulation.java) for how they are placed.
