# Results

<!-- Written by scripts/report.py from results/*.json. Do not edit by hand. -->

One recorded Nasdaq session, 2025-12-09 from 09:30 to 16:00: 19,335,598 trades, at most
754,275 in a minute. Against it, 100,000 made-up alerts on 5,479 symbols, up to
1,494 on one. Each row runs the service's own evaluator and database writer; only the matcher differs.

- **Decided** is the time from when a trade was due to the matcher firing the alert.
- **Saved** ends when the fired alert is committed in PostgreSQL. After that a crash cannot lose it.
- **Sent** ends when SNS has accepted the alert. SNS is simulated here and always answers after 20 ms, so this
  shows how the publisher copes with a burst and not how fast AWS is. Delivery to the user comes on top.
- These cover fired alerts only. **Furthest behind** is the worst lag of any trade.

## The whole session at 10x

![Worst lag per minute for each matcher](lag.svg)

| Matcher | Trades evaluated | Decided, p50 | Decided, p99 | Saved, p50 | Saved, p99 | Sent, p99 | Furthest behind |
|---|---:|---:|---:|---:|---:|---:|---:|
| Full scan | 27%, then stopped | 19.8 min (18.6 min to 19.8 min) | 80.1 min (77.5 min to 80.1 min) | 19.8 min (18.6 min to 19.8 min) | 80.1 min (77.5 min to 80.1 min) | 80.1 min (77.5 min to 80.1 min) | 81.9 min (79.7 min to 82.5 min) |
| Grouped by symbol | all | 0.011 ms (0.01 ms to 0.016 ms) | 5.9 ms (3.2 ms to 14 ms) | 1.5 ms (1.1 ms to 1.8 ms) | 42 ms (34 ms to 295 ms) | 665 ms (513 ms to 812 ms) | 33 ms (14 ms to 54 ms) |
| Sorted levels | all | 0.016 ms (0.011 ms to 0.016 ms) | 5.6 ms (1.4 ms to 8.6 ms) | 1.4 ms (0.95 ms to 1.6 ms) | 39 ms (30 ms to 40 ms) | 681 ms (497 ms to 753 ms) | 19 ms (5 ms to 28 ms) |

Median of 3 runs, each on a machine of its own, with the range in brackets. A run is stopped after 90 minutes;
the replay itself takes 39. The full scan's percentiles therefore describe only the part of the day it got
through, and would be worse if it had been left to finish.

## The first half hour at its original speed

| Matcher | Trades evaluated | Decided, p50 | Decided, p99 | Saved, p50 | Saved, p99 | Sent, p99 | Furthest behind |
|---|---:|---:|---:|---:|---:|---:|---:|
| Full scan | all | 3.5 min | 6.4 min | 3.5 min | 6.4 min | 6.4 min | 6.4 min |
| Grouped by symbol | all | 0.033 ms | 0.39 ms | 1.3 ms | 62 ms | 124 ms | 9.8 ms |
| Sorted levels | all | 0.022 ms | 0.55 ms | 1.5 ms | 6 ms | 51 ms | 4.7 ms |

The opening is the busiest stretch for alerts: 2,032,116 trades and 56,406 firings. One run each.
The alerts are placed using this half hour alone, so they are not the same ones as above.

The tape averages 1,129 trades per second here, close to what the full scan can do. How far it falls
behind at this speed therefore depends a lot on the processor the run happens to get.

## Capacity

Trades from 10:00 to 10:30, sent as fast as the matcher takes them. One run each.

| Matcher | Trades per second | Against the full scan |
|---|---:|---:|
| Full scan | 893 |  |
| Grouped by symbol | 534,145 | 598x |
| Sorted levels | 1,409,029 | 1,578x |

## Saving and sending faster

In the first version a burst of alerts waited for one thread that saved them, and then for one thread that sent
them to SNS, ten per request, one request after another. The first half hour at 10x, all settings one after
the other on the same machine, on three machines:

| p99 on machine 1 / 2 / 3 | Decided | Saved | Sent |
|---|---:|---:|---:|
| One writer, message built in the database, one request at a time | 2.6 ms / 1.6 ms / 1.8 ms | 155 ms / 258 ms / 113 ms | not measured |
| Cheaper rows | 4.6 ms / 2 ms / 3.3 ms | 73 ms / 277 ms / 72 ms | 29.3 s / 46.4 s / 28.9 s |
| Cheaper rows, 2 writers, 20 requests at a time | 3.8 ms / 3 ms / 10 ms | 35 ms / 223 ms / 61 ms | 713 ms / 546 ms / 710 ms |
| **Cheaper rows, 4 writers, 20 requests at a time (in use)** | 6.2 ms / 3.5 ms / 6.5 ms | 51 ms / 172 ms / 49 ms | 874 ms / 613 ms / 821 ms |
| Cheaper rows, 8 writers, 20 requests at a time | 13 ms / 3.3 ms / 5.5 ms | 70 ms / 255 ms / 41 ms | 972 ms / 770 ms / 927 ms |
| As in use, batches of up to 100 | 7.6 ms / 2.8 ms / 9.8 ms | 97 ms / 209 ms / 41 ms | 794 ms / 706 ms / 795 ms |
| As in use, batches of up to 5,000 | 6.5 ms / 3.2 ms / 5.3 ms | 61 ms / 212 ms / 55 ms | 778 ms / 884 ms / 812 ms |

Sending was by far the larger problem, and no measurement covered it until this comparison. For saving, the
work is in the rows and not in the commits, so larger batches do not help. The cost is a few milliseconds
on the decision, because more threads now share the same CPUs. Machine 2 saved more
slowly with every setting, most likely because of its disk. "Cheaper rows" is
[this migration](../service/src/main/resources/db/migration/V2__cheaper_firings.sql).

## Conditions

GitHub-hosted runners with 4 virtual CPUs, PostgreSQL 17 on the same machine, Java 21 with a 4 GB heap.
Runners do not all have the same processor; these runs saw:
AMD EPYC 7763 64-Core Processor; AMD EPYC 9V45 96-Core Processor; AMD EPYC 9V74 80-Core Processor; INTEL(R) XEON(R) PLATINUM 8573C; Intel(R) Xeon(R) 6973P-C.
Compare rows by their order of magnitude and not by a few percent.

Runs that finished the same tape fired exactly the same alerts, 112,720 over the whole session. The
report refuses to build if they differ.

Trades are those executed on Nasdaq itself, which is a part of the volume in US equities. The consolidated
feed is busier. The alerts are synthetic: see
[AlertPopulation](../bench/src/main/java/dev/crossline/bench/AlertPopulation.java) for how they are placed.
