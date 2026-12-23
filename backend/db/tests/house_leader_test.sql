-- B156 house leaders. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;
do $$ declare h1 uuid; h2 uuid; t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001';
  anaya uuid := '13000000-0000-4000-8000-000000000020'; me uuid := '13000000-0000-4000-8000-000000000001';
begin
  insert into house (tenant_id, campus_id, name) values (t, c, 'Leader Red') returning id into h1;
  insert into house (tenant_id, campus_id, name) values (t, c, 'Leader Blue') returning id into h2;
  insert into house_member (tenant_id, student_person_id, house_id, assigned_by) values (t, anaya, h1, me)
    on conflict (tenant_id, student_person_id) do update set house_id = h1;
  insert into ids values ('h1', h1), ('h2', h2);
end $$;
set local role schoomano_app;

-- HL1: only a member of the house can lead it, one captain and one vice-captain at a time, and a child holds one post.
do $$ declare h1 uuid; h2 uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
  anaya uuid := '13000000-0000-4000-8000-000000000020'; vivaan uuid := '13000000-0000-4000-8000-000000000021';
begin
  select v into h1 from ids where k = 'h1'; select v into h2 from ids where k = 'h2';
  begin insert into house_leader (tenant_id, house_id, student_person_id, role, appointed_by) values (t, h2, anaya, 'CAPTAIN', me);
    raise exception 'HL1 failed: non-member leads'; exception when check_violation then null; end;
  insert into house_leader (tenant_id, house_id, student_person_id, role, appointed_by) values (t, h1, anaya, 'CAPTAIN', me);
  begin insert into house_leader (tenant_id, house_id, student_person_id, role, appointed_by) values (t, h1, anaya, 'VICE_CAPTAIN', me);
    raise exception 'HL1 failed: two posts'; exception when unique_violation then null; end;
  begin insert into house_leader (tenant_id, house_id, student_person_id, role, appointed_by) values (t, h1, vivaan, 'CAPTAIN', me);
    raise exception 'HL1 failed: second captain'; exception when unique_violation or check_violation then null; end;
  raise notice 'HL1 pass';
end $$;

-- HL2: a post is ended once, never deleted or reopened; moving house ends the post; a retired house takes no new leader.
do $$ declare h1 uuid; h2 uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
  anaya uuid := '13000000-0000-4000-8000-000000000020'; id1 uuid; n int;
begin
  select v into h1 from ids where k = 'h1'; select v into h2 from ids where k = 'h2';
  select id into id1 from house_leader where student_person_id = anaya and ended_on is null;
  begin delete from house_leader where id = id1; raise exception 'HL2 failed: delete'; exception when insufficient_privilege or check_violation then null; end;
  update house_member set house_id = h2 where student_person_id = anaya;
  select count(*) into n from house_leader where id = id1 and ended_on is not null;
  if n <> 1 then raise exception 'HL2 failed: post not ended by the move'; end if;
  begin update house_leader set ended_on = null where id = id1; raise exception 'HL2 failed: reopened'; exception when check_violation then null; end;
  begin update house_leader set ended_on = current_date + 1 where id = id1; raise exception 'HL2 failed: ended twice'; exception when check_violation then null; end;
  update house set status = 'RETIRED' where id = h2;
  begin insert into house_leader (tenant_id, house_id, student_person_id, role, appointed_by) values (t, h2, anaya, 'CAPTAIN', me);
    raise exception 'HL2 failed: retired house'; exception when check_violation then null; end;
  raise notice 'HL2 pass';
end $$;
rollback;
\echo house_leader_test OK
