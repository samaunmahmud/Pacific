package com.pacific.marketplace.service.money;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * How much of a seller's money the marketplace may actually hand over, and when.
 *
 * <p>The ledger this replaces treated a sale as payable the moment the order was marked delivered.
 * That is the wrong moment. The buyer still has a return window — the order already records its
 * {@code returnDeadline} — so for those days the money is the marketplace's to hold, not the
 * seller's to take. Paying it out early is not a presentation problem: if the buyer then returns
 * the goods, the marketplace has to refund a customer with money it has already given away, and
 * its only recourse is a seller who may have nothing left and no obligation anyone enforced.
 * Every real marketplace holds funds for this reason.
 *
 * <p>So money here is in one of three states rather than one:
 *
 * <ul>
 *   <li><b>available</b> — past its return window, and payable now.
 *   <li><b>held</b> — earned but still inside the window. Visible to the seller, so the money is
 *       never hidden, but not payable.
 *   <li><b>owed back</b> — the seller's settled position has gone negative, because a refund
 *       landed after the money for it was paid out. Carried as a debt against future sales rather
 *       than quietly rounded to zero, which would be the marketplace absorbing the loss silently.
 * </ul>
 *
 * <p>Pure: no Spring, no database, no clock of its own. The instant to judge against is passed in,
 * so the same sequence of postings always gives the same answer.
 */
public final class Settlement {

    private Settlement() {
    }

    /** What a posting is for. Only {@link #SALE} and {@link #COMMISSION} are ever held. */
    public enum Kind {
        /** The seller's money from a delivered order. Positive. */
        SALE,
        /** The marketplace's cut. Negative, and held alongside the sale it belongs to. */
        COMMISSION,
        /** Money given back to a customer. Negative, and never held: a refund is owed at once. */
        REFUND,
        /** The marketplace returning its cut on refunded goods. Positive, owed at once. */
        COMMISSION_REFUND,
        /** Money actually sent to the seller. Negative, and immediate by definition. */
        PAYOUT
    }

    /**
     * One movement in a seller's ledger.
     *
     * @param availableFrom when this money becomes payable. For a sale and its commission that is
     *                      the order's return deadline; for everything else it is when it happened,
     *                      because a refund or a payout is not something to wait on.
     */
    public record Posting(Long orderId, Kind kind, BigDecimal amount, Instant availableFrom) {

        public Posting {
            if (amount == null) {
                throw new IllegalArgumentException("a posting needs an amount");
            }
            if (availableFrom == null) {
                throw new IllegalArgumentException("a posting needs to say when it is payable");
            }
        }
    }

    /**
     * A seller's money, split by what may be paid out now.
     *
     * @param available   payable today. Never negative: a negative settled position is reported as
     *                    {@code owedBack} instead, so "available" always answers the only question
     *                    a payout screen is asking.
     * @param held        earned but still inside a return window
     * @param owedBack    how far the settled position has gone below zero
     * @param nextRelease when the next held money becomes available, or null if nothing is held
     */
    public record Position(BigDecimal available,
                           BigDecimal held,
                           BigDecimal owedBack,
                           Instant nextRelease) {

        /** Everything the ledger adds up to, held money included. Can be negative. */
        public BigDecimal total() {
            return available.subtract(owedBack).add(held);
        }
    }

    /**
     * Works out where a seller stands at a given moment.
     *
     * <p>Held money is counted by its own release date rather than by status, so the answer moves
     * forward on its own as deadlines pass, with nothing to run and no state to get stale.
     */
    public static Position position(List<Posting> postings, Instant at) {
        BigDecimal settled = BigDecimal.ZERO;
        BigDecimal held = BigDecimal.ZERO;
        Instant next = null;

        for (Posting posting : postings) {
            if (posting.availableFrom().isAfter(at)) {
                held = held.add(posting.amount());
                if (next == null || posting.availableFrom().isBefore(next)) {
                    next = posting.availableFrom();
                }
            } else {
                settled = settled.add(posting.amount());
            }
        }

        // A negative settled position is a debt, not a negative amount of money to offer someone.
        // Splitting it out keeps "available" answerable without a caller having to remember to
        // clamp it, which is the kind of thing that gets forgotten on one screen out of five.
        BigDecimal available = settled.signum() >= 0 ? settled : BigDecimal.ZERO;
        BigDecimal owedBack = settled.signum() < 0 ? settled.negate() : BigDecimal.ZERO;
        return new Position(available, held, owedBack, next);
    }

    /**
     * The most that may be paid out right now.
     *
     * <p>Separate from {@link Position#available()} only so that the rule has one name and one
     * place: a payout screen, an API and a scheduled run must not each decide this for themselves.
     */
    public static BigDecimal payable(List<Posting> postings, Instant at) {
        return position(postings, at).available();
    }

    /**
     * When the held money is released, soonest first, so a seller can be told "£40 on 14 January"
     * rather than only a total they cannot plan around.
     */
    public static List<Posting> heldPostings(List<Posting> postings, Instant at) {
        return postings.stream()
                .filter(posting -> posting.availableFrom().isAfter(at))
                .sorted(Comparator.comparing(Posting::availableFrom))
                .toList();
    }
}
