-- B208 / M20: a campus library. Titles with a number of copies, and loans of those copies to enrolled students and active staff
-- of the same campus. A loan is issued once, may be renewed twice, and is closed by a return; nothing is deleted.
create table library_item (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  campus_id   uuid not null,
  title       text not null check (char_length(btrim(title)) between 1 and 200),
  author      text check (author is null or char_length(author) <= 120),
  isbn        text check (isbn is null or isbn ~ '^[0-9Xx-]{10,17}$'),
  category    text check (category is null or char_length(category) <= 60),
  copies      integer not null check (copies between 1 and 500),
  active      boolean not null default true,
  created_by  uuid not null,
  created_at  timestamptz not null default now(),
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);
create index library_item_by_campus on library_item (tenant_id, campus_id, title);

create table library_loan (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  item_id      uuid not null,
  borrower_id  uuid not null,
  issued_on    date not null,
  due_on       date not null,
  renewals     integer not null default 0 check (renewals between 0 and 2),
  returned_on  date,
  issued_by    uuid not null,
  returned_by  uuid,
  created_at   timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, item_id) references library_item(tenant_id, id),
  foreign key (tenant_id, borrower_id) references person(tenant_id, id),
  foreign key (tenant_id, issued_by) references person(tenant_id, id),
  foreign key (tenant_id, returned_by) references person(tenant_id, id),
  check (due_on >= issued_on and due_on <= issued_on + 90),
  check ((returned_on is null) = (returned_by is null)),
  check (returned_on is null or returned_on >= issued_on)
);
create unique index library_one_open_loan on library_loan (tenant_id, item_id, borrower_id) where returned_on is null;
create index library_loan_by_borrower on library_loan (tenant_id, borrower_id, issued_on desc);
create index library_loan_open on library_loan (tenant_id, item_id) where returned_on is null;

create function library_loan_guard() returns trigger language plpgsql as $$
declare it library_item%rowtype; open_n int;
begin
  if tg_op = 'DELETE' then raise exception 'loans are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if (new.id, new.tenant_id, new.item_id, new.borrower_id, new.issued_on, new.issued_by) is distinct from
       (old.id, old.tenant_id, old.item_id, old.borrower_id, old.issued_on, old.issued_by) then
      raise exception 'only the due date, renewals and the return can change' using errcode = 'check_violation';
    end if;
    if old.returned_on is not null then raise exception 'a returned loan is closed' using errcode = 'check_violation'; end if;
    if new.returned_on is null and new.renewals = old.renewals + 1 and new.due_on <= old.due_on then
      raise exception 'a renewal moves the due date forward' using errcode = 'check_violation';
    end if;
    if new.returned_on is null and new.renewals not in (old.renewals, old.renewals + 1) then
      raise exception 'one renewal at a time' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  select * into it from library_item where tenant_id = new.tenant_id and id = new.item_id;
  if not it.active then raise exception 'this title is withdrawn' using errcode = 'check_violation'; end if;
  if not (exists (select 1 from student_enrollment e where e.tenant_id = new.tenant_id and e.student_person_id = new.borrower_id
                    and e.campus_id = it.campus_id and e.status = 'ENROLLED')
          or exists (select 1 from staff_profile s where s.tenant_id = new.tenant_id and s.person_id = new.borrower_id
                       and s.campus_id = it.campus_id and s.status = 'ACTIVE')) then
    raise exception 'the borrower is not a student or staff member of this campus' using errcode = 'check_violation';
  end if;
  select count(*) into open_n from library_loan l where l.tenant_id = new.tenant_id and l.item_id = new.item_id and l.returned_on is null;
  if open_n >= it.copies then raise exception 'no copy is available' using errcode = 'check_violation'; end if;
  if new.returned_on is not null or new.renewals <> 0 then raise exception 'a new loan is open' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger library_loan_check before insert or update or delete on library_loan for each row execute function library_loan_guard();

create function library_item_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'titles are kept; withdraw them' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' and (new.tenant_id, new.campus_id) is distinct from (old.tenant_id, old.campus_id) then
    raise exception 'a title stays at its campus' using errcode = 'check_violation';
  end if;
  if tg_op = 'UPDATE' and new.copies < (select count(*) from library_loan l where l.tenant_id = new.tenant_id and l.item_id = new.id and l.returned_on is null) then
    raise exception 'fewer copies than are out on loan' using errcode = 'check_violation';
  end if;
  return coalesce(new, old);
end $$;
create trigger library_item_check before update or delete on library_item for each row execute function library_item_guard();

alter table library_item enable row level security;
alter table library_item force row level security;
create policy tenant_isolation on library_item using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table library_loan enable row level security;
alter table library_loan force row level security;
create policy tenant_isolation on library_loan using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (title, author, isbn, category, copies, active) on library_item to schoomano_app;
grant select, insert, update (due_on, renewals, returned_on, returned_by) on library_loan to schoomano_app;
