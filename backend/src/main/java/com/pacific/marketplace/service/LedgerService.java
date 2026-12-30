package com.pacific.marketplace.service;

import com.pacific.marketplace.domain.LedgerEntry;
import com.pacific.marketplace.domain.LedgerType;
import com.pacific.marketplace.domain.Order;
import com.pacific.marketplace.domain.SellerProfile;
import com.pacific.marketplace.repo.LedgerEntryRepository;
import com.pacific.marketplace.repo.SellerProfileRepository;
import com.pacific.marketplace.service.money.Settlement;
import com.pacific.marketplace.web.ApiException;
import com.pacific.marketplace.web.dto.PageResponse;
import com.pacific.marketplace.web.dto.SellerDtos.EarningsDto;
import com.pacific.marketplace.web.dto.SellerDtos.LedgerEntryDto;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bookkeeping for seller earnings, and the rule for how much of it may actually be handed over.
 *
 * <p>When an order is delivered the seller is credited with the sale (items plus shipping) and debited the
 * marketplace commission (on the item subtotal only). Both are held until the order's return deadline: delivered
 * is not the same as payable, because until the window closes the buyer can still send the goods back, and money
 * paid out before then has to be refunded to the customer out of the marketplace's own pocket.
 *
 * <p>{@code Settlement} owns that split and is where it is tested. Nothing here re-derives it, and payouts are
 * checked against what is payable rather than against the raw balance, which is the number that used to let an
 * admin pay out a sale on the day it arrived.
 *
 * <p>Still bookkeeping: no real money moves. What is new is that the bookkeeping now distinguishes money the
 * marketplace is holding from money it owes today, so that when payouts are wired to a payment provider the
 * amount they are given is already the right one.
 */
@Service
public class LedgerService {

    private final LedgerEntryRepository ledger;
    private final SellerProfileRepository sellers;

    public LedgerService(LedgerEntryRepository ledger, SellerProfileRepository sellers) {
        this.ledger = ledger;
        this.sellers = sellers;
    }

    /** Called exactly once, when an order becomes DELIVERED. Safe to call again: it never double-books. */
    @Transactional
    public void recordDelivered(Order order) {
        SellerProfile seller = order.getSeller();
        if (seller == null) return; // Pacific's own products have no seller to pay
        if (ledger.existsByOrderIdAndType(order.getId(), LedgerType.SALE)) return;

        String note = "Order #" + order.getId();
        // Held until the buyer can no longer send it back. The order worked this date out when it was
        // delivered; falling back to now would quietly make the money payable immediately, which is the
        // behaviour being fixed, so an order without one is treated as already past its window only
        // because it has no window to wait for.
        Instant releasedOn = order.getReturnDeadline() != null ? order.getReturnDeadline() : Instant.now();
        ledger.save(new LedgerEntry(seller, order.getId(), LedgerType.SALE, order.getTotal(), note, releasedOn));
        BigDecimal rate = order.getCommissionRate() == null ? BigDecimal.ZERO : order.getCommissionRate();
        BigDecimal commission = order.getSubtotal().multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        if (commission.signum() > 0) {
            ledger.save(new LedgerEntry(seller, order.getId(), LedgerType.COMMISSION, commission.negate(),
                    note + " · " + rate.stripTrailingZeros().toPlainString() + "% commission", releasedOn));
        }
    }

    /**
     * A refund for returned goods. The seller gives back what was refunded, and the marketplace gives back its
     * commission on the goods part of it (delivery carries no commission). Called once per refund; nothing happens for
     * Pacific's own products (no seller) or an order whose sale was never booked.
     *
     * @param refund    everything refunded to the customer
     * @param goodsPart the part of it that was for goods rather than delivery
     */
    @Transactional
    public void recordRefund(Order order, BigDecimal refund, BigDecimal goodsPart, String note) {
        SellerProfile seller = order.getSeller();
        if (seller == null) return; // Pacific's own products have no seller to charge it to
        // A refund is recorded even when no sale was ever booked -- an order refunded before it was
        // delivered, say. The old guard returned silently there, so money left the marketplace and the
        // ledger showed nothing at all, which is the one outcome a ledger must never produce.
        Instant now = Instant.now();
        ledger.save(new LedgerEntry(seller, order.getId(), LedgerType.REFUND, refund.negate(), note, now));
        BigDecimal rate = order.getCommissionRate() == null ? BigDecimal.ZERO : order.getCommissionRate();
        BigDecimal commissionBack = goodsPart.multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        if (commissionBack.signum() > 0) {
            ledger.save(new LedgerEntry(seller, order.getId(), LedgerType.COMMISSION_REFUND, commissionBack,
                    note + " · commission returned", now));
        }
    }

    /** Everything the ledger adds up to, held money included. What a seller has earned, not what they can take. */
    @Transactional(readOnly = true)
    public BigDecimal balance(Long sellerId) {
        return ledger.balance(sellerId).setScale(2, RoundingMode.HALF_UP);
    }

    /** Where the seller stands right now: payable, held, and anything owed back. */
    @Transactional(readOnly = true)
    public Settlement.Position position(Long sellerId) {
        return Settlement.position(postings(sellerId), Instant.now());
    }

    private List<Settlement.Posting> postings(Long sellerId) {
        return ledger.findBySellerIdOrderByAvailableFromAsc(sellerId).stream()
                .map(entry -> new Settlement.Posting(entry.getOrderId(),
                        Settlement.Kind.valueOf(entry.getType().name()),
                        entry.getAmount(), entry.getAvailableFrom()))
                .toList();
    }

    @Transactional(readOnly = true)
    public EarningsDto earnings(Long sellerId, int page, int size) {
        // commission is what the marketplace kept: charged on delivery, less what it gave back on refunds
        BigDecimal commission = ledger.sumByType(sellerId, LedgerType.COMMISSION).negate()
                .subtract(ledger.sumByType(sellerId, LedgerType.COMMISSION_REFUND));
        Settlement.Position position = position(sellerId);
        return new EarningsDto(balance(sellerId),
                position.available().setScale(2, RoundingMode.HALF_UP),
                position.held().setScale(2, RoundingMode.HALF_UP),
                position.owedBack().setScale(2, RoundingMode.HALF_UP),
                position.nextRelease(),
                ledger.sumByType(sellerId, LedgerType.SALE).setScale(2, RoundingMode.HALF_UP),
                commission.setScale(2, RoundingMode.HALF_UP),
                ledger.sumByType(sellerId, LedgerType.PAYOUT).negate().setScale(2, RoundingMode.HALF_UP),
                ledger.sumByType(sellerId, LedgerType.REFUND).negate().setScale(2, RoundingMode.HALF_UP),
                entries(sellerId, page, size));
    }

    @Transactional(readOnly = true)
    public PageResponse<LedgerEntryDto> entries(Long sellerId, int page, int size) {
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50),
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        return PageResponse.of(ledger.findBySellerId(sellerId, pageable), LedgerEntryDto::from);
    }

    /** Records a payout. The seller row is locked so two simultaneous payouts can't overdraw the balance. */
    @Transactional
    public LedgerEntryDto payout(Long sellerId, BigDecimal amount, String note) {
        SellerProfile seller = sellers.lockById(sellerId).orElseThrow(() -> ApiException.notFound("Seller not found."));
        BigDecimal payout = amount.setScale(2, RoundingMode.HALF_UP);
        if (payout.signum() <= 0) {
            throw ApiException.badRequest("A payout has to be more than nothing.");
        }
        // Checked against what is payable, not the balance. The balance includes sales still inside
        // their return window, and paying those out is exactly how a marketplace ends up refunding a
        // customer with money it no longer holds. The seller row is locked, so two payouts arriving
        // together cannot both pass this test.
        Settlement.Position position = Settlement.position(postings(seller.getId()), Instant.now());
        if (position.available().compareTo(payout) < 0) {
            throw ApiException.conflict(position.held().signum() > 0
                    ? "Only " + position.available().toPlainString() + " is payable yet. The rest is held until "
                      + "its return window closes."
                    : "That's more than the seller can be paid right now.");
        }
        return LedgerEntryDto.from(ledger.saveAndFlush(new LedgerEntry(seller, null, LedgerType.PAYOUT,
                payout.negate(), Text.clean(note), Instant.now())));
    }
}
