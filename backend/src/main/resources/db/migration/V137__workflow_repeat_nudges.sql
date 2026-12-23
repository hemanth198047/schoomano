-- B181 / M26: repeating reminders. A request that stays at the same step is reminded again after the repeat interval, up
-- to three reminders and three escalations in all for that step; each one is a numbered round that is recorded once.
-- With no repeat interval the behaviour is the old one: one reminder and one escalation per step.

alter table workflow_nudge add column round int not null default 1 check (round between 1 and 3);
alter table workflow_nudge drop constraint workflow_nudge_tenant_id_request_id_position_kind_key;
alter table workflow_nudge add constraint workflow_nudge_once_per_round unique (tenant_id, request_id, position, kind, round);

create function workflow_overdue(p_remind interval, p_escalate interval, p_repeat interval)
  returns table (t_id uuid, req_id uuid, step_no integer, nudge_kind text, round_no integer)
  language sql stable security definer set search_path = public as $$
  with w as (
    select r.tenant_id, r.id, r.current_step,
           coalesce((select max(x.decided_at) from workflow_decision x where x.tenant_id = r.tenant_id and x.request_id = r.id), r.submitted_at) as since
      from workflow_request r where r.status = 'PENDING'
  ), c as (
    select w.*, k.kind, k.after,
           (select count(*) from workflow_nudge n where n.tenant_id = w.tenant_id and n.request_id = w.id and n.position = w.current_step and n.kind = k.kind) as done,
           (select max(n.sent_at) from workflow_nudge n where n.tenant_id = w.tenant_id and n.request_id = w.id and n.position = w.current_step and n.kind = k.kind) as last_sent
      from w cross join lateral (values ('REMINDER', p_remind), ('ESCALATION', p_escalate)) as k(kind, after)
  )
  select c.tenant_id, c.id, c.current_step, c.kind, (c.done + 1)::int
    from c
   where not (c.kind = 'REMINDER' and clock_timestamp() - c.since >= p_escalate)
     and ((c.done = 0 and clock_timestamp() - c.since >= c.after)
          or (c.done between 1 and 2 and p_repeat is not null and clock_timestamp() - c.last_sent >= p_repeat))
   order by c.since limit 200
$$;
revoke all on function workflow_overdue(interval, interval, interval) from public;
grant execute on function workflow_overdue(interval, interval, interval) to schoomano_app;
