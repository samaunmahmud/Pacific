package com.pacific.marketplace.service.money;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The marketplace's cut, and how much of it to give back when goods come back.
 *
 * <p>Commission is charged once, on the whole item subtotal, and rounded to the penny. Goods can come back in
 * several pieces, though: a customer may return one item this week and another the next, and each return is
 * refunded on its own. The obvious way to give the commission back is to work it out afresh on each piece, but
 * rounded pieces do not add up to a rounded whole. At 1% a fifty-pence item rounds a half-penny up to a penny
 * every time, so a hundred and twenty of them returned one by one give back twice the commission that was ever
 * charged; a forty-nine-penny item rounds down to nothing every time, and the seller never sees a penny of it
 * back. Neither is a rare shape: half of ordinary mixed baskets returned item by item come out wrong somewhere.
 *
 * <p>So nothing here is worked out per piece. {@link #toGiveBack} asks what the commission should be on
 * everything returned so far, takes off what has already been given back, and hands over the difference. The
 * pieces then add to the whole by construction rather than by luck, and a fully returned order gives back
 * exactly what it was charged, whether it came back in one return or in fifty.
 */
public final class Commission {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal NOTHING = BigDecimal.ZERO.setScale(2);

    private Commission() {
    }

    /** The commission on this much goods, at this percentage rate, to the penny. */
    public static BigDecimal on(BigDecimal goods, BigDecimal ratePercent) {
        if (goods == null || ratePercent == null || goods.signum() <= 0 || ratePercent.signum() <= 0) {
            return NOTHING;
        }
        return goods.multiply(ratePercent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }

    /**
     * What to give back now, so that what has been given back in all is the commission on all the goods returned.
     *
     * @param goodsReturnedInAll everything that has come back, this return included
     * @param ratePercent        the rate the order was placed at
     * @param givenBackAlready   commission already returned on earlier pieces of this order
     */
    public static BigDecimal toGiveBack(BigDecimal goodsReturnedInAll, BigDecimal ratePercent,
                                        BigDecimal givenBackAlready) {
        BigDecimal owed = on(goodsReturnedInAll, ratePercent);
        BigDecimal already = givenBackAlready == null ? NOTHING : givenBackAlready;
        BigDecimal back = owed.subtract(already);
        // Never negative. An order written by the old arithmetic can already have had more back than it owes, and
        // that is not a reason to take money off a seller now; it just means nothing more is due.
        return back.signum() <= 0 ? NOTHING : back.setScale(2, RoundingMode.HALF_UP);
    }
}
