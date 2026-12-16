# Design notes

How a trade becomes an alert, what can go wrong on the way, and why it is built this way.

## The rule

An alert is **armed** or **waiting**. An armed alert fires when a trade reaches its price, and then waits.
It is armed again once the price has moved back past the threshold by a band, 0.25% unless the user picks
another. Without the band, a price hovering at $187.00 would fire the alert on every trade.

- A percent move ("tell me if it drops 5%") is turned into a price when the alert is created. The evaluator
  only ever compares prices.
- An alert created when the price is already past its threshold starts out waiting. There is nothing to
  cross yet.
- An armed alert fires on a gap too. If a stock closes at 198 and opens at 203, an alert at 200 fires on
  the first trade.
- Prices are whole numbers of 1/10,000 dollar, so "did it reach 187.30" never depends on floating point.

## Matching

Three matchers implement the same rules, and a test drives all of them with the same random trades and
alerts to check that they agree.

1. **Full scan.** One list, read for every trade. 100,000 checks per trade, nearly all of them for other symbols.
2. **Grouped by symbol.** A trade reads only its own symbol's alerts.
3. **Sorted levels.** Each alert waits on exactly one price: its threshold while armed, its re-arm price
   afterwards. Those prices sit in two `TreeMap`s per symbol, one for prices reached on the way up and one
   for the way down. A trade looks at the nearest level on each side. If neither is reached, it is done.

The service uses the third. [RESULTS.md](RESULTS.md) shows that grouping by symbol is by far the larger step.
Sorting more than doubles the capacity again and lowers the worst case, since the busiest symbols also have the
most alerts. On a typical trade the two are equally fast.

## One thread decides

Trades and alert changes go through one queue to one thread, which owns the matcher. There are no locks,
and an alert takes effect at a definite point between two trades. Splitting the symbols over several
threads would be simple, but one thread has far more capacity than the feed needs.

The queue is bounded. When it fills, the feed has to wait. Trades are not dropped, because the dropped one
could be the trade that crossed a threshold.

## Not losing a fired alert

The evaluator hands fired alerts to four writer threads, which save them in batches. An alert always goes to
the same writer, so its changes are saved in order. One transaction marks the alert as waiting and adds an
**outbox** row. A publisher sends outbox rows to SNS, up to 20 requests of ten alerts at the same time, and
then marks the accepted ones as published. Each step can fail:

| Crash | What happens |
|---|---|
| Before the transaction commits | The alert is still armed in the database, so it fires again on the next trade past its price. If the price has gone back by then, that firing is lost. |
| After the commit, before publishing | The row is still unpublished. The next start sends it. |
| After publishing, before marking the row | It is sent again with the same event id. |
| In a consumer, before it deletes the message | SQS delivers it again. After five tries it goes to a dead-letter queue, which raises an alarm. |

So events can arrive twice, and every consumer expects that. The event id is the alert id and the number of
the firing, so a repeat always has the same one:

- **History** uses it as the primary key.
- **The browser** keys its list by it.
- **The Lambda** claims each event and channel in DynamoDB before it sends. If the text message fails after
  the email went out, only the text message is tried again. If the function dies while sending, the claim
  lapses after 90 seconds and another delivery sends it. An email can go out twice only if the function dies
  between sending and recording it.

## Why SNS in front of three queues

In-app push, history and email/SMS have different speeds and fail for different reasons. With a queue each,
a slow mail provider does not hold up the browser. The service publishes once and does not know who
listens. A filter on the third subscription keeps alerts without email or SMS away from the Lambda.

Messages carry an email address or phone number only if the user chose that channel for that alert. The
topic and queues are encrypted, and the Lambda logs event ids and never addresses.

## The live feed

`AlpacaFeed` reads trades from Alpaca's stream. It skips sale conditions that do not set a last price, such
as odd lots, late reports and average-price trades, because those can print well away from the market. It
pings, notices a silent connection, reconnects with growing pauses and subscribes again. The free plan
covers 30 symbols, so the API turns down the 31st with an explanation.

## Measuring

The replay counts latency from the moment a trade was **due**. When the evaluator falls behind, its queue
fills and the replay itself is held up. Timing from the actual send would leave that wait out and make the
slow matcher look fast (coordinated omission). A test covers this with a matcher that is slow on purpose.

Nasdaq's files are an order feed. An execution names the order it filled and not a price, so the decoder
follows every order of the day to price each trade.

## Limits

- **One instance.** The evaluator's state is in memory, so a second copy of the service would fire every
  alert twice. Growing past one machine means giving each instance its own symbols.
- **In-app push** reaches tabs connected to this instance, for the same reason.
- **Trades during a restart are missed.** The evaluator continues from the next trade.
- **A burst still takes time to clear.** At the open, thousands of alerts can fire within a second, and the
  last of them wait for the ones before. At ten times the normal speed this decides the p99 of saved and sent
  alerts. [RESULTS.md](RESULTS.md) shows what parallel saving and sending gained.
- **Accounts are basic.** Email addresses are not verified, there is no password reset, and the login has
  no rate limit. Add these before letting strangers in.
- **PostgreSQL runs on the same instance** as the service, on its own volume. There are no automatic backups.
