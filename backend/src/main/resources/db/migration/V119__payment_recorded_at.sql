-- B152 follow-up: part payments need an order, so the latest reference can be shown.
alter table vendor_payment add column recorded_at timestamptz not null default clock_timestamp();
