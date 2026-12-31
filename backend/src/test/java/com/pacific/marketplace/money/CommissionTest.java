package com.pacific.marketplace.money;

import com.pacific.marketplace.service.money.Commission;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Goods come back in pieces and the commission has to come back with them. These tests are about the pieces adding
 * up: the old arithmetic worked each piece out on its own, and rounded pieces do not add up to a rounded whole.
 */
class CommissionTest {

    /** The arithmetic this replaced: each piece rounded on its own. Kept so the tests can show what it did. */
    private static BigDecimal perPiece(BigDecimal goods, BigDecimal rate) {
        return goods.multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    /** Walks a list of returned pieces through the new rule and totals what went back. */
    private static BigDecimal givenBackInAll(List<BigDecimal> pieces, BigDecimal rate) {
        BigDecimal soFar = BigDecimal.ZERO;
        BigDecimal back = BigDecimal.ZERO;
        for (BigDecimal piece : pieces) {
            soFar = soFar.add(piece);
            back = back.add(Commission.toGiveBack(soFar, rate, back));
        }
        return back;
    }

    private static List<BigDecimal> copies(String each, int count) {
        List<BigDecimal> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(new BigDecimal(each));
        }
        return items;
    }

    @Test
    @DisplayName("a fully returned order gives back exactly the commission it was charged")
    void wholeOrderReturnedGivesBackWhatWasCharged() {
        BigDecimal rate = new BigDecimal("1");
        List<BigDecimal> items = copies("0.50", 120);
        BigDecimal charged = Commission.on(new BigDecimal("60.00"), rate);

        assertThat(charged).isEqualByComparingTo("0.60");
        assertThat(givenBackInAll(items, rate)).isEqualByComparingTo(charged);
    }

    @Test
    @DisplayName("the old arithmetic gave back double on fifty-pence items at one per cent")
    void showsTheOverpaymentItReplaces() {
        BigDecimal rate = new BigDecimal("1");
        BigDecimal old = BigDecimal.ZERO;
        for (BigDecimal piece : copies("0.50", 120)) {
            old = old.add(perPiece(piece, rate));
        }
        // A half-penny rounded up, a hundred and twenty times.
        assertThat(old).isEqualByComparingTo("1.20");
        assertThat(Commission.on(new BigDecimal("60.00"), rate)).isEqualByComparingTo("0.60");
    }

    @Test
    @DisplayName("the old arithmetic gave back nothing at all on forty-nine-pence items")
    void showsTheUnderpaymentItReplaces() {
        BigDecimal rate = new BigDecimal("1");
        List<BigDecimal> items = copies("0.49", 120);
        BigDecimal old = BigDecimal.ZERO;
        for (BigDecimal piece : items) {
            old = old.add(perPiece(piece, rate));
        }
        // Just under a half-penny each time, so it rounded away and the seller never saw it again.
        assertThat(old).isEqualByComparingTo("0.00");
        assertThat(givenBackInAll(items, rate)).isEqualByComparingTo("0.59");
    }

    @Test
    @DisplayName("however a basket is broken up, the whole of it gives back the same")
    void theOrderOfTheReturnsDoesNotMatter() {
        Random random = new Random(11);
        String[] rates = {"1", "2.5", "5", "7.5", "10", "12", "15", "17.5", "20", "25", "30"};

        for (int run = 0; run < 20_000; run++) {
            BigDecimal rate = new BigDecimal(rates[random.nextInt(rates.length)]);
            List<BigDecimal> items = new ArrayList<>();
            BigDecimal subtotal = BigDecimal.ZERO;
            int count = 2 + random.nextInt(11);
            for (int i = 0; i < count; i++) {
                BigDecimal price = BigDecimal.valueOf(1 + random.nextInt(5000), 2);
                items.add(price);
                subtotal = subtotal.add(price);
            }

            BigDecimal charged = Commission.on(subtotal, rate);
            assertThat(givenBackInAll(items, rate))
                    .as("basket of %s at %s%% returned one item at a time", items, rate)
                    .isEqualByComparingTo(charged);

            java.util.Collections.shuffle(items, random);
            assertThat(givenBackInAll(items, rate))
                    .as("the same basket returned in another order")
                    .isEqualByComparingTo(charged);
        }
    }

    @Test
    @DisplayName("a part of an order gives back the commission on that part, no more")
    void aPartialReturnGivesBackItsOwnShare() {
        BigDecimal rate = new BigDecimal("15");
        BigDecimal firstBack = Commission.toGiveBack(new BigDecimal("20.00"), rate, BigDecimal.ZERO);
        assertThat(firstBack).isEqualByComparingTo("3.00");

        BigDecimal secondBack = Commission.toGiveBack(new BigDecimal("50.00"), rate, firstBack);
        assertThat(secondBack).isEqualByComparingTo("4.50");
        assertThat(firstBack.add(secondBack)).isEqualByComparingTo(Commission.on(new BigDecimal("50.00"), rate));
    }

    @Test
    @DisplayName("an order the old arithmetic overpaid is left alone rather than clawed back")
    void neverTakesMoneyBackOffASeller() {
        BigDecimal rate = new BigDecimal("1");
        // 1.20 already went back on 60.00 of goods, which only ever owed 0.60.
        assertThat(Commission.toGiveBack(new BigDecimal("60.00"), rate, new BigDecimal("1.20")))
                .isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("nothing is owed on no goods, at no rate, or on a missing rate")
    void theEmptyCases() {
        assertThat(Commission.on(BigDecimal.ZERO, new BigDecimal("15"))).isEqualByComparingTo("0.00");
        assertThat(Commission.on(new BigDecimal("10.00"), BigDecimal.ZERO)).isEqualByComparingTo("0.00");
        assertThat(Commission.on(new BigDecimal("10.00"), null)).isEqualByComparingTo("0.00");
        assertThat(Commission.on(null, new BigDecimal("15"))).isEqualByComparingTo("0.00");
        assertThat(Commission.toGiveBack(new BigDecimal("10.00"), new BigDecimal("15"), null))
                .isEqualByComparingTo("1.50");
    }
}
