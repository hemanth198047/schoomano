-- B156 / M18 house leaders. A house has at most one captain and one vice-captain at a time, chosen from the house's own
-- children. A post is ended (never deleted), and ends by itself when the child moves to another house.
create table house_leader (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  house_id          uuid not null,
  student_person_id uuid not null,
  role              text not null check (role in ('CAPTAIN','VICE_CAPTAIN')),
  appointed_on      date not null default current_date,
  appointed_by      uuid not null,
  ended_on          date,
  foreign key (tenant_id, house_id) references house(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, appointed_by) references person(tenant_id, id),
  check (ended_on is null or ended_on >= appointed_on)
);
create unique index house_leader_one_per_role on house_leader (tenant_id, house_id, role) where ended_on is null;
create unique index house_leader_one_post_each on house_leader (tenant_id, student_person_id) where ended_on is null;
alter table house_leader enable row level security;
alter table house_leader force row level security;
create policy tenant_isolation on house_leader using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (ended_on) on house_leader to schoomano_app;

create function house_leader_guard() returns trigger language plpgsql as $$
declare h house%rowtype;
begin
  if tg_op = 'DELETE' then raise exception 'house leaders are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if old.ended_on is not null or new.ended_on is null then
      raise exception 'a post can only be ended, once' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if new.ended_on is not null then raise exception 'a new post starts open' using errcode = 'check_violation'; end if;
  select * into h from house where tenant_id = new.tenant_id and id = new.house_id;
  if h.status <> 'ACTIVE' then raise exception 'the house is retired' using errcode = 'check_violation'; end if;
  if not exists (select 1 from house_member m where m.tenant_id = new.tenant_id and m.house_id = new.house_id
                    and m.student_person_id = new.student_person_id) then
    raise exception 'a house leader must be a member of the house' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger house_leader_guard before insert or update or delete on house_leader for each row execute function house_leader_guard();

-- A child who moves to another house leaves any post in the old one.
create function house_leader_move() returns trigger language plpgsql as $$
begin
  if new.house_id is distinct from old.house_id then
    update house_leader set ended_on = greatest(current_date, appointed_on)
     where tenant_id = old.tenant_id and student_person_id = old.student_person_id and ended_on is null;
  end if;
  return new;
end $$;
create trigger house_leader_move after update on house_member for each row execute function house_leader_move();
