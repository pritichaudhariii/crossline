#!/usr/bin/env python3
"""Turns results/*.json into docs/RESULTS.md and docs/lag.svg. Standard library only."""
import json
import math
from pathlib import Path
from statistics import median

ROOT = Path(__file__).resolve().parent.parent
MATCHERS = [("full-scan", "Full scan"), ("symbol-scan", "Grouped by symbol"), ("sorted", "Sorted levels")]


def load(kind):
    runs = {}
    for path in sorted((ROOT / "results").glob(f"{kind}-*.json")):
        run = json.loads(path.read_text())
        runs.setdefault(run["matcher"], []).append(run)
    return runs


def ms(value):
    if value >= 60_000:
        return f"{value / 60_000:.1f} min"
    if value >= 1_000:
        return f"{value / 1_000:.1f} s"
    if value >= 10:
        return f"{value:.0f} ms"
    return f"{value:.2g} ms"


def spread(runs, *keys):
    """Median of the repeats, with the range when there is more than one."""
    values = []
    for run in runs:
        for key in keys:
            run = run[key]
        values.append(run)
    if len(values) == 1:
        return ms(values[0])
    return f"{ms(median(values))} ({ms(min(values))} to {ms(max(values))})"


def latency_table(runs):
    rows = ["| Matcher | Trades evaluated | Decided, p50 | Decided, p99 | Saved, p50 | Saved, p99 | Sent, p99 | Furthest behind |",
            "|---|---:|---:|---:|---:|---:|---:|---:|"]
    for key, name in MATCHERS:
        r = runs[key]
        share = median(x["tradesEvaluated"] / x["tapeTrades"] for x in r)
        done = "all" if all(x["completed"] for x in r) else f"{share:.0%}, then stopped"
        rows.append("| " + " | ".join([
            name, done, spread(r, "tradeToDecisionMs", "p50"), spread(r, "tradeToDecisionMs", "p99"),
            spread(r, "tradeToCommitMs", "p50"), spread(r, "tradeToCommitMs", "p99"),
            spread(r, "tradeToPublishMs", "p99"), spread(r, "tradeLagMs", "max")]) + " |")
    return "\n".join(rows)


def capacity_table(runs):
    base = runs["full-scan"][0]["tradesPerSecond"]
    rows = ["| Matcher | Trades per second | Against the full scan |", "|---|---:|---:|"]
    for key, name in MATCHERS:
        rate = runs[key][0]["tradesPerSecond"]
        rows.append(f"| {name} | {rate:,} | {'' if rate == base else f'{rate / base:,.0f}x'} |")
    return "\n".join(rows)


TUNING = [("old", "One writer, message built in the database, one request at a time"),
          ("w1-b500-p1", "Cheaper rows"),
          ("w2-b500-p20", "Cheaper rows, 2 writers, 20 requests at a time"),
          ("w4-b500-p20", "**Cheaper rows, 4 writers, 20 requests at a time (in use)**"),
          ("w8-b500-p20", "Cheaper rows, 8 writers, 20 requests at a time"),
          ("w4-b100-p20", "As in use, batches of up to 100"),
          ("w4-b5000-p20", "As in use, batches of up to 5,000")]


def tuning_table():
    machines = [1, 2, 3]
    rows = ["| p99 on machine 1 / 2 / 3 | Decided | Saved | Sent |", "|---|---:|---:|---:|"]
    for key, name in TUNING:
        runs = [json.loads((ROOT / "results" / f"tuning-{key}-{m}.json").read_text()) for m in machines]
        cell = lambda field: " / ".join(ms(r[field]["p99"]) for r in runs) if field in runs[0] else "not measured"
        rows.append(f"| {name} | {cell('tradeToDecisionMs')} | {cell('tradeToCommitMs')} | {cell('tradeToPublishMs')} |")
    return "\n".join(rows)


def check_same_firings(*groups):
    """Every run that reached the end of the same tape must have fired exactly the same alerts."""
    for runs in groups:
        finished = [r for rs in runs.values() for r in rs if r["completed"]]
        if len({(r["firingsChecksum"], r["firings"]) for r in finished}) > 1:
            raise SystemExit("finished runs disagree about which alerts fired")


def cpu_count():
    """The number of CPUs, which has to be the same in every published run for them to be comparable."""
    counts = {json.loads(path.read_text())["cpus"] for path in (ROOT / "results").glob("*.json")}
    if len(counts) != 1:
        raise SystemExit(f"runs come from machines with different numbers of CPUs: {sorted(counts)}")
    return counts.pop()


def chart(runs):
    """Worst lag in each minute of the session, log scale, first repeat of each matcher."""
    width, height, left, right, top, bottom = 860, 400, 66, 150, 62, 40
    low, high = -1, 7  # 0.1 ms to 10,000 s
    plot_w, plot_h = width - left - right, height - top - bottom
    x = lambda minute: left + plot_w * minute / 390
    y = lambda value: top + plot_h * (high - math.log10(min(max(value, 10 ** low), 10 ** high))) / (high - low)
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" role="img" '
           'aria-labelledby="t" font-family="system-ui, -apple-system, Segoe UI, sans-serif" font-size="12">',
           '<title id="t">Worst lag per minute of a trading day replayed at ten times its speed, for three matchers</title>',
           "<style>.bg{fill:#fff}.ink{fill:#191919}.soft{fill:#666}.grid{stroke:#e6e6e6}"
           ".l{fill:none;stroke-width:2;stroke-linejoin:round}.s0{stroke:#257de0}.s1{stroke:#f47230}.s2{stroke:#00b894}"
           "@media(prefers-color-scheme:dark){.bg{fill:#191919}.ink{fill:#efefef}.soft{fill:#9c9c9c}.grid{stroke:#333}"
           ".s0{stroke:#338ced}.s1{stroke:#e76624}.s2{stroke:#00a888}}</style>",
           f'<rect class="bg" width="{width}" height="{height}"/>',
           '<text class="ink" x="16" y="24" font-size="15" font-weight="600">How far behind the feed each matcher fell</text>',
           '<text class="soft" x="16" y="43">Worst lag in each minute of the session at 10x speed, 100,000 alerts, log scale</text>']
    for exponent in range(low, high + 1, 2):
        value = 10 ** exponent
        label = f"{value:g} ms" if value < 1000 else f"{value / 1000:,.0f} s"
        out.append(f'<line class="grid" x1="{left}" x2="{left + plot_w}" y1="{y(value):.1f}" y2="{y(value):.1f}"/>'
                   f'<text class="soft" x="{left - 8}" y="{y(value) + 4:.1f}" text-anchor="end">{label}</text>')
    for hour in range(10, 17):
        out.append(f'<text class="soft" x="{x(hour * 60 - 570):.1f}" y="{height - 16}" text-anchor="middle">{hour}:00</text>')
    ends = []
    for i, (key, name) in enumerate(MATCHERS):
        run = runs[key][0]
        points = [(m, lag) for m, (lag, n) in enumerate(zip(run["maxLagMsPerMinute"], run["tradesPerMinute"])) if n]
        out.append(f'<polyline class="l s{i}" points="' + " ".join(f"{x(m + 0.5):.1f},{y(v):.1f}" for m, v in points) + '"/>')
        note = "" if run["completed"] else f"stopped after {run['wallSeconds'] / 60:.0f} min"
        ends.append([x(points[-1][0] + 0.5) + 8, y(median(v for _, v in points[-15:])), name, note, i])
    ends.sort(key=lambda e: e[1])
    for above, below in zip(ends, ends[1:]):
        if abs(above[0] - below[0]) < 120:
            below[1] = max(below[1], above[1] + 18)
    for ex, ey, name, note, i in ends:
        out.append(f'<line class="l s{i}" x1="{ex:.1f}" x2="{ex + 12:.1f}" y1="{ey:.1f}" y2="{ey:.1f}"/>'
                   f'<text class="ink" x="{ex + 17:.1f}" y="{ey + 4:.1f}">{name}</text>')
        if note:
            out.append(f'<text class="soft" x="{ex + 17:.1f}" y="{ey + 19:.1f}">{note}</text>')
    out.append("</svg>")
    return "\n".join(out) + "\n"


def main():
    replay, realtime, capacity = load("replay"), load("realtime"), load("capacity")
    check_same_firings(replay, realtime, capacity)
    best = replay["sorted"][0]
    opening = realtime["sorted"][0]
    cpus = sorted({r["cpuModel"] for g in (replay, realtime, capacity) for rs in g.values() for r in rs})
    text = f"""# Results

<!-- Written by scripts/report.py from results/*.json. Do not edit by hand. -->

One recorded Nasdaq session, {best['day']} from 09:30 to 16:00: {best['tapeTrades']:,} trades, at most
{best['busiestMinuteTrades']:,} in a minute. Against it, {int(best['alerts']):,} made-up alerts on {best['symbolsWithAlerts']:,} symbols, up to
{best['mostAlertsOnOneSymbol']:,} on one. Each row runs the service's own evaluator and database writer; only the matcher differs.

- **Decided** is the time from when a trade was due to the matcher firing the alert.
- **Saved** ends when the fired alert is committed in PostgreSQL. After that a crash cannot lose it.
- **Sent** ends when SNS has accepted the alert. SNS is simulated here and always answers after 20 ms, so this
  shows how the publisher copes with a burst and not how fast AWS is. Delivery to the user comes on top.
- These cover fired alerts only. **Furthest behind** is the worst lag of any trade.

## The whole session at 10x

![Worst lag per minute for each matcher](lag.svg)

{latency_table(replay)}

Median of {len(replay['sorted'])} runs, each on a machine of its own, with the range in brackets. A run is stopped after 90 minutes;
the replay itself takes 39. The full scan's percentiles therefore describe only the part of the day it got
through, and would be worse if it had been left to finish.

## The first half hour at its original speed

{latency_table(realtime)}

The opening is the busiest stretch for alerts: {opening['tapeTrades']:,} trades and {opening['firings']:,} firings. One run each.
The alerts are placed using this half hour alone, so they are not the same ones as above.

The tape averages {opening['tradesPerSecond']:,} trades per second here, close to what the full scan can do. How far it falls
behind at this speed therefore depends a lot on the processor the run happens to get.

## Capacity

Trades from 10:00 to 10:30, sent as fast as the matcher takes them. One run each.

{capacity_table(capacity)}

## Saving and sending faster

In the first version a burst of alerts waited for one thread that saved them, and then for one thread that sent
them to SNS, ten per request, one request after another. The first half hour at 10x, all settings one after
the other on the same machine, on three machines:

{tuning_table()}

Sending was by far the larger problem, and no measurement covered it until this comparison. For saving, the
work is in the rows and not in the commits, so larger batches do not help. The cost is a few milliseconds
on the decision, because more threads now share the same CPUs. Machine 2 saved more
slowly with every setting, most likely because of its disk. "Cheaper rows" is
[this migration](../service/src/main/resources/db/migration/V2__cheaper_firings.sql).

## Conditions

GitHub-hosted runners with {cpu_count()} virtual CPUs, PostgreSQL 17 on the same machine, Java 21 with a 4 GB heap.
Runners do not all have the same processor; these runs saw:
{'; '.join(cpus)}.
Compare rows by their order of magnitude and not by a few percent.

Runs that finished the same tape fired exactly the same alerts, {best['firings']:,} over the whole session. The
report refuses to build if they differ.

Trades are those executed on Nasdaq itself, which is a part of the volume in US equities. The consolidated
feed is busier. The alerts are synthetic: see
[AlertPopulation](../bench/src/main/java/dev/crossline/bench/AlertPopulation.java) for how they are placed.
"""
    (ROOT / "docs" / "RESULTS.md").write_text(text)
    (ROOT / "docs" / "lag.svg").write_text(chart(replay))


if __name__ == "__main__":
    main()
