-- When each ledger entry's money becomes the seller's to take.
--
-- A sale used to be payable the moment an order was marked delivered, which ignores the buyer's
-- return window -- a date the order already records. Paying out inside that window means that if
-- the goods come back, the marketplace refunds the customer with money it has already given away.
--
-- Backfilled rather than left null: existing rows are all historic, so the date that is true for
-- them is the one they already had. A sale's release is its order's return deadline where the
-- order is still around, and its own created_at otherwise; everything else -- refunds, payouts,
-- commission given back -- was never money to wait on, so it is payable when it happened.
alter table ledger_entries
    add column available_from datetime(6) null;

update ledger_entries e
    left join orders o on o.id = e.order_id
set e.available_from = case
        when e.entry_type in ('SALE', 'COMMISSION') then coalesce(o.return_deadline, e.created_at)
        else e.created_at
    end
where e.available_from is null;

alter table ledger_entries
    modify column available_from datetime(6) not null;

-- Reading a seller's position walks their whole ledger and splits it on this date.
create index idx_ledger_entries_seller_available on ledger_entries (seller_id, available_from);
