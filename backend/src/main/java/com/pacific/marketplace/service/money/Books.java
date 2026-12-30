package com.pacific.marketplace.service.money;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Whether every penny the marketplace took in is still accounted for.
 *
 * <p>The seller ledger answers "what do we owe this seller". Nobody could ask the other question:
 * of all the money buyers have handed over, where is it now? A marketplace holds other people's
 * money between a card being charged and a seller being paid, and a book that cannot be
 * reconciled is one that cannot be audited — a rounding error, a double credit or a refund that
 * went out without being recorded would all sit there indefinitely with nothing to notice them.
 *
 * <p>So there is one identity, and it either holds or it does not:
 *
 * <pre>
 *   taken from buyers - given back to buyers
 *       = commission kept + paid to sellers + owed to sellers + held for orders not yet delivered
 * </pre>
 *
 * <p>The last term is the one that is easy to forget and the reason this is worth writing down.
 * A buyer pays at checkout; the seller is credited at delivery. In between, the marketplace is
 * holding money that belongs to somebody else and that no ledger row mentions. Leaving it out of
 * the identity would make every healthy marketplace look short by exactly its undelivered orders.
 *
 * <p>Nothing here corrects anything. A reconciliation that quietly posts an adjustment to make
 * itself balance has destroyed the only signal it existed to give. It reports the difference and
 * where the sides disagree, and a person decides.
 *
 * <p>Pure: no Spring, no database, no clock.
 */
public final class Books {

    private Books() {
    }

    /**
     * What the marketplace took and what it did with it, all as positive amounts.
     *
     * @param takenFromBuyers   payments that actually completed
     * @param givenBackToBuyers refunds that actually went out
     * @param commissionKept    the marketplace's cut on delivered orders, net of cut given back
     * @param paidToSellers     money actually sent to sellers
     * @param owedToSellers     the sellers' ledger balances: earned, not yet sent
     * @param heldForUndelivered money taken for orders that have not been delivered, so no seller
     *                          has been credited with it yet
     */
    public record Sides(BigDecimal takenFromBuyers,
                        BigDecimal givenBackToBuyers,
                        BigDecimal commissionKept,
                        BigDecimal paidToSellers,
                        BigDecimal owedToSellers,
                        BigDecimal heldForUndelivered) {

        /** What came in and stayed in. */
        public BigDecimal cameIn() {
            return takenFromBuyers.subtract(givenBackToBuyers);
        }

        /** Where that money is now, according to everything else the system recorded. */
        public BigDecimal accountedFor() {
            return commissionKept.add(paidToSellers).add(owedToSellers).add(heldForUndelivered);
        }
    }

    /** One side of the identity, for showing a person where it went wrong. */
    public record Line(String what, BigDecimal amount) {
    }

    /**
     * @param balances   whether the two sides agree exactly
     * @param difference what came in, less what is accounted for. Positive means the marketplace
     *                   holds money nothing explains; negative means it has recorded obligations
     *                   it never took the money for, which is the worse of the two.
     */
    public record Reconciliation(boolean balances,
                                 BigDecimal cameIn,
                                 BigDecimal accountedFor,
                                 BigDecimal difference,
                                 List<Line> lines,
                                 String verdict) {
    }

    /** Checks the identity and says, in words, what the answer means. */
    public static Reconciliation check(Sides sides) {
        BigDecimal cameIn = sides.cameIn();
        BigDecimal accountedFor = sides.accountedFor();
        BigDecimal difference = cameIn.subtract(accountedFor);
        boolean balances = difference.compareTo(BigDecimal.ZERO) == 0;

        List<Line> lines = new ArrayList<>();
        lines.add(new Line("Taken from buyers", sides.takenFromBuyers()));
        lines.add(new Line("Given back to buyers", sides.givenBackToBuyers().negate()));
        lines.add(new Line("Commission kept", sides.commissionKept().negate()));
        lines.add(new Line("Paid to sellers", sides.paidToSellers().negate()));
        lines.add(new Line("Owed to sellers", sides.owedToSellers().negate()));
        lines.add(new Line("Held for orders not yet delivered", sides.heldForUndelivered().negate()));

        return new Reconciliation(balances, cameIn, accountedFor, difference, List.copyOf(lines),
                verdict(balances, difference));
    }

    private static String verdict(boolean balances, BigDecimal difference) {
        if (balances) {
            return "Every penny taken from a buyer is accounted for.";
        }
        if (difference.signum() > 0) {
            return "The marketplace is holding " + difference.abs().toPlainString()
                    + " that nothing explains. Money arrived and no record says whose it is.";
        }
        return "The books owe " + difference.abs().toPlainString()
                + " more than the marketplace ever took. Something has been credited twice, or "
                + "credited without a payment behind it.";
    }
}
