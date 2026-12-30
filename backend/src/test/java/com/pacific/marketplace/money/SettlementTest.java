package com.pacific.marketplace.money;

import com.pacific.marketplace.service.money.Settlement;
import com.pacific.marketplace.service.money.Settlement.Kind;
import com.pacific.marketplace.service.money.Settlement.Position;
import com.pacific.marketplace.service.money.Settlement.Posting;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** What a seller may actually be paid, and when the rest of it unlocks. */
class SettlementTest {

    private static final Instant DELIVERED = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant WINDOW_CLOSES = Instant.parse("2026-01-15T10:00:00Z");

    private static Posting sale(String amount, Instant availableFrom) {
        return new Posting(1L, Kind.SALE, new BigDecimal(amount), availableFrom);
    }

    private static Posting commission(String amount, Instant availableFrom) {
        return new Posting(1L, Kind.COMMISSION, new BigDecimal(amount), availableFrom);
    }

    @Test
    void moneyInsideTheReturnWindowIsVisibleButNotPayable() {
        List<Posting> ledger = List.of(sale("100.00", WINDOW_CLOSES), commission("-10.00", WINDOW_CLOSES));

        Position position = Settlement.position(ledger, DELIVERED);

        // The whole point: delivered is not the same as payable.
        assertThat(position.available()).isEqualByComparingTo("0.00");
        assertThat(position.held()).isEqualByComparingTo("90.00");
        assertThat(position.nextRelease()).isEqualTo(WINDOW_CLOSES);
    }

    @Test
    void theSameMoneyIsPayableOnceTheWindowHasClosed() {
        List<Posting> ledger = List.of(sale("100.00", WINDOW_CLOSES), commission("-10.00", WINDOW_CLOSES));

        Position position = Settlement.position(ledger, WINDOW_CLOSES.plusSeconds(1));

        assertThat(position.available()).isEqualByComparingTo("90.00");
        assertThat(position.held()).isEqualByComparingTo("0.00");
        // Nothing left waiting, so there is no date to promise.
        assertThat(position.nextRelease()).isNull();
    }

    @Test
    void releaseNeedsNoScheduledJob() {
        List<Posting> ledger = List.of(sale("50.00", WINDOW_CLOSES));

        // Read at the exact instant the window closes: available, not held. The boundary belongs
        // to the seller, and nothing had to run overnight to make it so.
        assertThat(Settlement.position(ledger, WINDOW_CLOSES).available()).isEqualByComparingTo("50.00");
    }

    @Test
    void aRefundIsOwedAtOnceRatherThanWaitingItsTurn() {
        List<Posting> ledger = List.of(
                sale("100.00", WINDOW_CLOSES),
                new Posting(1L, Kind.REFUND, new BigDecimal("-100.00"), DELIVERED));

        Position position = Settlement.position(ledger, DELIVERED);

        // The sale is still held, the refund has already bitten. The seller is down £100 today.
        assertThat(position.held()).isEqualByComparingTo("100.00");
        assertThat(position.owedBack()).isEqualByComparingTo("100.00");
        assertThat(position.available()).isEqualByComparingTo("0.00");
    }

    @Test
    void aRefundAfterThePayoutLeavesADebtRatherThanANegativeBalance() {
        Instant paid = WINDOW_CLOSES.plusSeconds(60);
        List<Posting> ledger = List.of(
                sale("100.00", WINDOW_CLOSES),
                commission("-10.00", WINDOW_CLOSES),
                new Posting(null, Kind.PAYOUT, new BigDecimal("-90.00"), paid),
                new Posting(1L, Kind.REFUND, new BigDecimal("-100.00"), paid.plusSeconds(60)),
                new Posting(1L, Kind.COMMISSION_REFUND, new BigDecimal("10.00"), paid.plusSeconds(60)));

        Position position = Settlement.position(ledger, paid.plusSeconds(120));

        // This is the case the old ledger could reach and had no word for: the money is gone and
        // the customer still has to be refunded. Saying "available: -£90" invites a screen to show
        // it as money. It is a debt, and it is named as one.
        assertThat(position.available()).isEqualByComparingTo("0.00");
        assertThat(position.owedBack()).isEqualByComparingTo("90.00");
        assertThat(position.total()).isEqualByComparingTo("-90.00");
    }

    @Test
    void aDebtIsWorkedOffByTheNextSaleRatherThanForgiven() {
        Instant later = WINDOW_CLOSES.plusSeconds(600);
        List<Posting> ledger = List.of(
                new Posting(1L, Kind.REFUND, new BigDecimal("-90.00"), DELIVERED),
                new Posting(2L, Kind.SALE, new BigDecimal("140.00"), later));

        assertThat(Settlement.position(ledger, DELIVERED).owedBack()).isEqualByComparingTo("90.00");
        Position after = Settlement.position(ledger, later);
        assertThat(after.owedBack()).isEqualByComparingTo("0.00");
        assertThat(after.available()).isEqualByComparingTo("50.00");
    }

    @Test
    void payableIsTheOneRuleAPayoutScreenAsks() {
        List<Posting> ledger = List.of(sale("100.00", WINDOW_CLOSES), sale("40.00", DELIVERED));

        assertThat(Settlement.payable(ledger, DELIVERED)).isEqualByComparingTo("40.00");
        assertThat(Settlement.payable(ledger, WINDOW_CLOSES)).isEqualByComparingTo("140.00");
    }

    @Test
    void heldMoneyIsListedByWhenItUnlocks() {
        Instant soon = DELIVERED.plusSeconds(1000);
        List<Posting> ledger = List.of(sale("10.00", WINDOW_CLOSES), sale("20.00", soon), sale("5.00", DELIVERED));

        List<Posting> held = Settlement.heldPostings(ledger, DELIVERED);

        assertThat(held).hasSize(2);
        assertThat(held.get(0).availableFrom()).isEqualTo(soon);
        assertThat(held.get(1).availableFrom()).isEqualTo(WINDOW_CLOSES);
    }

    @Test
    void anEmptyLedgerIsZeroRatherThanAnError() {
        Position position = Settlement.position(List.of(), DELIVERED);

        assertThat(position.available()).isEqualByComparingTo("0");
        assertThat(position.held()).isEqualByComparingTo("0");
        assertThat(position.owedBack()).isEqualByComparingTo("0");
        assertThat(position.nextRelease()).isNull();
    }

    /**
     * The split is only worth anything if it never loses a penny, so it is tested by trying to
     * break it rather than by confirming the cases above. Thirty thousand random ledgers, mixed
     * signs, mixed release dates, read at a random moment: available minus what is owed back, plus
     * what is held, must always come to exactly the sum of the postings.
     */
    @Test
    void noSequenceOfPostingsEverCreatesOrLosesMoney() {
        Random random = new Random(20261230L);
        Instant start = Instant.parse("2026-01-01T00:00:00Z");

        for (int trial = 0; trial < 30_000; trial++) {
            List<Posting> ledger = new ArrayList<>();
            BigDecimal sum = BigDecimal.ZERO;
            int count = 1 + random.nextInt(12);
            for (int i = 0; i < count; i++) {
                BigDecimal amount = BigDecimal.valueOf(random.nextInt(400_000) - 200_000, 2);
                Instant availableFrom = start.plusSeconds(random.nextInt(2_000_000));
                ledger.add(new Posting((long) i, Kind.values()[random.nextInt(Kind.values().length)],
                        amount, availableFrom));
                sum = sum.add(amount);
            }
            Instant at = start.plusSeconds(random.nextInt(2_000_000));

            Position position = Settlement.position(ledger, at);

            assertThat(position.total()).as("trial %d conserves the money", trial).isEqualByComparingTo(sum);
            assertThat(position.available().signum()).as("trial %d available is never negative", trial)
                    .isGreaterThanOrEqualTo(0);
            assertThat(position.owedBack().signum()).as("trial %d a debt is never negative", trial)
                    .isGreaterThanOrEqualTo(0);
            assertThat(position.available().signum() > 0 && position.owedBack().signum() > 0)
                    .as("trial %d is not owed money and in debt at once", trial).isFalse();
            assertThat(Settlement.payable(ledger, at)).isEqualByComparingTo(position.available());

            Instant earliestHeld = ledger.stream().map(Posting::availableFrom)
                    .filter(when -> when.isAfter(at)).min(Instant::compareTo).orElse(null);
            assertThat(Objects.equals(earliestHeld, position.nextRelease()))
                    .as("trial %d names the next release date", trial).isTrue();
        }
    }
}
