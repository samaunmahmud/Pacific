-- When each ledger entry's money becomes the seller's to take.
--
-- A sale used to be payable the moment an order was marked delivered, which ignores the buyer's
-- return window -- a date the order already records. Paying out inside that window means that if
-- the goods come back, the marketplace refunds the customer with money it has already given away.
--
-- Written to run on both MySQL and the H2-in-MySQL-mode the tests use, so: no UPDATE ... JOIN
-- (H2 rejects it) and no MODIFY COLUMN (not portable, and nothing else in this folder relies on
-- it). The column arrives NOT NULL with a placeholder default, is backfilled, and then loses the
-- default -- which both accept -- so there is never a moment when a null could be written.
alter table ledger_entries
    add column available_from datetime(6) not null default '1970-01-01 00:00:00.000000';

-- Existing rows are all historic, so the date that is true for them is the one they already had.
-- A sale's release is its order's return deadline where the order is still around, and its own
-- created_at otherwise; everything else -- refunds, payouts, commission given back -- was never
-- money to wait on, so it is payable from when it happened.
update ledger_entries
set available_from = case
        when entry_type in ('SALE', 'COMMISSION')
            then coalesce((select o.return_deadline from orders o where o.id = ledger_entries.order_id),
                          created_at)
        else created_at
    end;

-- Dropping the placeholder matters: left in place, a row inserted without a release date would
-- silently become payable in 1970, which is the dangerous direction. Without it such an insert
-- fails instead.
alter table ledger_entries
    alter column available_from drop default;

-- Reading a seller's position walks their whole ledger and splits it on this date.
create index idx_ledger_entries_seller_available on ledger_entries (seller_id, available_from);
