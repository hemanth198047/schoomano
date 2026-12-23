-- B182 / M26: a chain can name one person who is told whenever a request waiting on it is escalated, in addition to
-- school leadership. It is chosen when the chain is drafted and, like the steps, never changes afterwards: the application
-- has no right to update the column.
alter table workflow_definition add column escalate_to uuid;
alter table workflow_definition add foreign key (tenant_id, escalate_to) references person(tenant_id, id);
