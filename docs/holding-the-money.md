# Holding the money until it's really the seller's

## The problem

Pacific credited a seller the moment an order was marked **delivered**, and an admin could pay that
money out the same day.

Delivered is not the same as payable. The buyer still has a return window — the order already
records its own `returnDeadline` — and inside that window the goods can come back. If the money has
already left, the marketplace has to refund the customer out of its own pocket and then chase a
seller who may have nothing left. This is why every real marketplace holds funds, and it is the
difference between bookkeeping and a payment system.

The old `balance()` was a single number: everything the ledger added up to. The payout check
compared against it. So the check passed on money that was still a fortnight from being safe.

## What changed

A ledger entry now carries **`available_from`**: when that money becomes the seller's to take. For
a sale and its commission that is the order's return deadline. For a refund, a returned commission
or a payout it is the moment it happened, because none of those is something to wait on.

A seller's position is then three numbers rather than one:

| | |
|---|---|
| **available** | past its return window, payable today |
| **held** | earned, inside a window, visible but not payable |
| **owed back** | the settled position has gone below zero |

Release needs no scheduled job. Held money is counted by comparing its own date against *now*, so
the position moves forward on its own as deadlines pass. There is nothing to run overnight and no
state to get stale, which also means no window where a crashed job leaves a seller unpaid.

## Owed back, rather than a negative balance

The case the old ledger could reach and had no word for: a sale is delivered, the window closes, the
seller is paid, and *then* the buyer returns the goods. The seller's position goes negative.

Reporting that as `available: -£90` invites a screen to print it as money, which it is not. It is a
debt. It is named as one, it is carried against future sales — the next delivered order works it off
before anything becomes payable again — and it is shown to the seller rather than quietly absorbed.

## Two smaller things this fixed

`recordRefund` used to return silently when no sale had been booked for the order, and that guard
was removed so a refund is always recorded.

To be accurate about what that was worth: **it was not fixing an open hole.** A refund only ever
follows a return, a return requires the order to be `DELIVERED`, and delivery always books the
sale — so the guard could not be reached and no money was leaking. The change stands as defence in
depth, because this method should not rely on an invariant enforced two services away to avoid
writing a false balance, but the original claim here overstated it.

A payout of zero or a negative amount was accepted.

## How it is known to be right

`Settlement` is pure: no Spring, no database, no clock of its own — the instant to judge against is
passed in, so the same ledger always gives the same answer.

Its one real claim is that splitting a ledger into available, held and owed-back never invents or
loses a penny. That is tested by trying to break it rather than by confirming it: **30,000 random
ledgers**, mixed signs, mixed release dates, read at a random moment, asserting every time that
`available − owedBack + held` comes to exactly the sum of the postings, that neither available nor
the debt is ever negative, that the two are never both non-zero, and that the promised next release
date really is the earliest held one. No failures.

The release boundary is tested at the exact instant the window closes: it belongs to the seller.

## What this is not yet

Still bookkeeping — no real money moves, and the README says so. What is new is that the
bookkeeping now tells the marketplace apart from the seller, so when payouts are wired to a
provider the amount handed over is already the right one.

The honest next steps, in order of how much they matter:

1. **Double entry.** The ledger is per-seller and single-sided. There is no marketplace cash
   account, so you cannot ask "how much is Pacific holding on behalf of sellers right now?" and
   prove it against what the card processor actually settled. A book that cannot be reconciled is
   one that cannot be audited.
2. **A payout lifecycle.** A payout is one row written by an admin. A real one is requested →
   in transit → paid or failed, idempotent, retried, and reconciled against the provider.
3. **Reserves.** Holding a percentage back from new sellers is the standard answer to the
   owed-back case, which this names but does not prevent.
