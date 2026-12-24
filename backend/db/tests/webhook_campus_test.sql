-- B188 campus-specific webhook endpoints. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into webhook_endpoint (id, tenant_id, name, url, secret, event_types, campus_id, created_at) values
  ('1f000000-0000-4000-8000-0000000000c1', '10000000-0000-4000-8000-000000000001', 'All', 'https://a.example.test/hook', 's', '{academic.year_rolled_over,config.published}', null, now() - interval '1 hour'),
  ('1f000000-0000-4000-8000-0000000000c2', '10000000-0000-4000-8000-000000000001', 'North', 'https://n.example.test/hook', 's', '{academic.year_rolled_over,config.published}', '12000000-0000-4000-8000-000000000001', now() - interval '1 hour'),
  ('1f000000-0000-4000-8000-0000000000c3', '10000000-0000-4000-8000-000000000001', 'South', 'https://s.example.test/hook', 's', '{academic.year_rolled_over,config.published}', '12000000-0000-4000-8000-000000000002', now() - interval '1 hour');
update outbox_event set webhooked_at = now() where webhooked_at is null;
insert into outbox_event (id, tenant_id, aggregate_type, aggregate_id, event_type, payload) values
  ('1e100000-0000-4000-8000-0000000000c1', '10000000-0000-4000-8000-000000000001', 'academic_year', '15000000-0000-4000-8000-000000000001', 'academic.year_rolled_over', '{}'),
  ('1e100000-0000-4000-8000-0000000000c2', '10000000-0000-4000-8000-000000000001', 'config', 'x', 'config.published', '{}');
select webhook_fan_out(100);

-- WC1: an endpoint for a campus gets that campus's events only; a school-wide endpoint gets everything; a school-wide event
-- (no campus) goes to school-wide endpoints only.
do $$ begin
  if (select count(*) from webhook_delivery where endpoint_id = '1f000000-0000-4000-8000-0000000000c1') <> 2 then raise exception 'WC1 failed: school-wide endpoint missed an event'; end if;
  if (select count(*) from webhook_delivery where endpoint_id = '1f000000-0000-4000-8000-0000000000c2' and outbox_event_id = '1e100000-0000-4000-8000-0000000000c1') <> 1 then
    raise exception 'WC1 failed: North missed its own event'; end if;
  if (select count(*) from webhook_delivery where endpoint_id = '1f000000-0000-4000-8000-0000000000c3') <> 0 then raise exception 'WC1 failed: South got North''s event'; end if;
  if (select count(*) from webhook_delivery where endpoint_id = '1f000000-0000-4000-8000-0000000000c2' and outbox_event_id = '1e100000-0000-4000-8000-0000000000c2') <> 0 then
    raise exception 'WC1 failed: a campus endpoint got a school-wide event'; end if;
  raise notice 'WC1 pass: campus endpoints get their own campus only';
end $$;

-- WC2: an endpoint can only name a campus of its own school.
do $$ begin
  begin insert into webhook_endpoint (tenant_id, name, url, secret, event_types, campus_id) values
    ('10000000-0000-4000-8000-000000000001', 'Nowhere', 'https://x.example.test/hook', 's', '{config.published}', '12000000-0000-4000-8000-0000000000ff');
    raise exception 'WC2 failed: unknown campus accepted'; exception when foreign_key_violation then null; end;
  if outbox_campus('10000000-0000-4000-8000-000000000001', 'academic_year', 'not-a-uuid') is not null then raise exception 'WC2 failed: bad id gave a campus'; end if;
  raise notice 'WC2 pass: campus must exist';
end $$;
rollback;
