package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.FileScanner;
import com.schoomano.platform.UploadedFile;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M26 workflow. Campus leaders design approval chains (ordered steps, each naming the role that must approve), publish
 * them as fixed versions, and staff submit requests that walk the chain one step at a time. Decisions are permanent, a
 * requester never decides their own request, and the database checks that the decider holds the step's role.
 */
@RestController
@RequestMapping("/api/v1")
public class WorkflowController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ApprovalNotifier notifier;
    private final AttachmentStore files;
    private final FileScanner scanner;

    public WorkflowController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ApprovalNotifier notifier, AttachmentStore files, FileScanner scanner) {
        this.files = files;
        this.scanner = scanner;
        this.notifier = notifier;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    /** mode is SINGLE (default), ANY_OF (one of roleKey and alsoRoleKeys approves) or ALL_OF (every one of them approves, in any order). */
    public record StepInput(@NotBlank @Pattern(regexp = "^[a-z][a-z0-9_]{2,40}$") String roleKey, @NotBlank @Size(min = 2, max = 80) String label,
                            @Pattern(regexp = "SINGLE|ANY_OF|ALL_OF") String mode,
                            @Size(max = 3) List<@Pattern(regexp = "^[a-z][a-z0-9_]{2,40}$") String> alsoRoleKeys) { }

    public record ChainCreate(@NotBlank @Pattern(regexp = "^[a-z][a-z0-9-]{2,40}$") String chainKey, @NotBlank @Size(min = 3, max = 120) String name,
                              @NotEmpty @Size(max = 8) List<@Valid StepInput> steps, UUID escalateToPersonId) { }

    public record DecisionLine(String roleKey, String decision, String decidedBy, String note, OffsetDateTime decidedAt) { }

    /** decision, decidedBy, note and decidedAt describe the latest decision at the step; decisions lists all of them (several at an ALL_OF step). */
    public record StepView(int position, String roleKey, String label, String decision, String decidedBy, String note, OffsetDateTime decidedAt,
                           String mode, List<String> alsoRoleKeys, List<DecisionLine> decisions) { }

    public record ChainView(UUID id, String chainKey, int version, String name, String status, List<StepView> steps, String escalateTo) { }

    public record RequestCreate(@NotNull UUID chainId, @NotBlank @Size(min = 3, max = 160) String subject, @Size(max = 2000) String details,
                                @jakarta.validation.constraints.Min(1) Long amountPaise) { }

    public record DecisionCreate(@NotNull @Pattern(regexp = "APPROVED|REJECTED") String decision, @Size(max = 1000) String note) { }

    public record RequestView(UUID id, String chainName, int chainVersion, String subject, String details, String status, int currentStep,
                              String waitingFor, String requester, boolean mine, OffsetDateTime submittedAt, OffsetDateTime closedAt, List<StepView> steps) { }

    // ---- chains ----------------------------------------------------------------------------------------------

    @PostMapping("/campuses/{campusId}/workflow-chains")
    @ResponseStatus(HttpStatus.CREATED)
    public ChainView draft(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody ChainCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.WORKFLOW_DESIGN, campusId);
            if (req.escalateToPersonId() != null && jdbc.queryForObject(
                "select count(*) from staff_profile where person_id = ? and campus_id = ? and status = 'ACTIVE'", Long.class, req.escalateToPersonId(), campusId) == 0) {
                throw ApiException.badRequest("unknown_escalation_person", "Choose a member of this campus's staff to be told of overdue requests.");
            }
            Integer last = jdbc.queryForObject("select max(version) from workflow_definition where campus_id = ? and chain_key = ?", Integer.class, campusId, req.chainKey());
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into workflow_definition (tenant_id, campus_id, chain_key, version, name, created_by, escalate_to) values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.chainKey(), last == null ? 1 : last + 1, req.name().trim(), ctx.actor().personId(),
                    req.escalateToPersonId());
                int pos = 1;
                for (StepInput s : req.steps()) {
                    String mode = s.mode() == null ? "SINGLE" : s.mode();
                    List<String> also = s.alsoRoleKeys() == null ? List.of() : s.alsoRoleKeys().stream().distinct().toList();
                    if ("SINGLE".equals(mode) ? !also.isEmpty() : (also.isEmpty() || also.contains(s.roleKey()))) {
                        throw ApiException.badRequest("invalid_roles", "A step for several roles needs at least one other role, and a single-role step takes none.");
                    }
                    UUID stepId = jdbc.queryForObject("insert into workflow_step (tenant_id, definition_id, position, role_key, label, mode) values (?, ?, ?, ?, ?, ?) returning id",
                        UUID.class, ctx.tenant().value(), id, pos++, s.roleKey(), s.label().trim(), mode);
                    for (String role : also) {
                        jdbc.update("insert into workflow_step_role (tenant_id, step_id, role_key) values (?, ?, ?)", ctx.tenant().value(), stepId, role);
                    }
                }
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "chain_conflict", "Someone just drafted a version of this chain. Try again.");
            }
            audit.write(jdbc, ctx, "workflow.chain_drafted", "workflow_definition", id.toString(), "SUCCESS", null, Map.of("chainKey", req.chainKey()));
            return chain(jdbc, id);
        });
    }

    @GetMapping("/campuses/{campusId}/workflow-chains")
    public List<ChainView> chains(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            boolean reader = allowed(jdbc, ctx, Permission.WORKFLOW_READ, campusId);
            if (!reader) {
                require(jdbc, ctx, Permission.WORKFLOW_SUBMIT, campusId);
            }
            List<UUID> ids = jdbc.queryForList("select id from workflow_definition where campus_id = ? " + (reader ? "" : "and status = 'PUBLISHED' ")
                + "order by chain_key, version desc", UUID.class, campusId);
            List<ChainView> out = new ArrayList<>();
            for (UUID id : ids) {
                out.add(chain(jdbc, id));
            }
            return out;
        });
    }

    @PostMapping("/workflow-chains/{id}/publish")
    public ChainView publish(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> row = jdbc.queryForList("select campus_id, chain_key, status from workflow_definition where id = ?", id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.WORKFLOW_DESIGN, (UUID) row.get("campus_id"));
            if (!"DRAFT".equals(row.get("status"))) {
                throw new ApiException(HttpStatus.CONFLICT, "not_a_draft", "Only a draft can be published.");
            }
            try {
                jdbc.update("update workflow_definition set status = 'RETIRED' where campus_id = ? and chain_key = ? and status = 'PUBLISHED'",
                    row.get("campus_id"), row.get("chain_key"));
                jdbc.update("update workflow_definition set status = 'PUBLISHED', published_at = clock_timestamp() where id = ?", id);
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("no_steps", "A chain needs at least one step before it is published.");
            }
            audit.write(jdbc, ctx, "workflow.chain_published", "workflow_definition", id.toString(), "SUCCESS", null, Map.of());
            return chain(jdbc, id);
        });
    }

    // ---- requests --------------------------------------------------------------------------------------------

    @PostMapping("/campuses/{campusId}/workflow-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public RequestView submit(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody RequestCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.WORKFLOW_SUBMIT, campusId);
            try {
                // A rule of the campus may send a request of this size down a different chain (routing by amount).
                UUID chain = jdbc.queryForObject("select workflow_route_chain(?, ?, ?)", UUID.class, req.chainId(), req.amountPaise(), ctx.actor().personId());
                UUID id = jdbc.queryForObject("""
                    insert into workflow_request (tenant_id, campus_id, definition_id, requester_id, subject, details) values (?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, chain, ctx.actor().personId(), req.subject().trim(),
                    req.details() == null || req.details().isBlank() ? null : req.details().trim());
                audit.write(jdbc, ctx, "workflow.request_submitted", "workflow_request", id.toString(), "SUCCESS", null,
                    chain.equals(req.chainId()) ? Map.of() : Map.of("routedFrom", req.chainId().toString()));
                notifier.waiting(jdbc, id);
                return request(jdbc, ctx, id);
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("unknown_chain", "Choose a published approval chain of this campus.");
            }
        });
    }

    @GetMapping("/campuses/{campusId}/workflow-requests")
    public List<RequestView> requests(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(defaultValue = "mine") String view) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID me = ctx.actor().personId();
            List<UUID> ids;
            switch (view) {
                case "mine" -> {
                    require(jdbc, ctx, Permission.WORKFLOW_SUBMIT, campusId);
                    ids = jdbc.queryForList("select id from workflow_request where campus_id = ? and requester_id = ? order by submitted_at desc limit 100", UUID.class, campusId, me);
                }
                case "inbox" -> {
                    requireDecider(jdbc, ctx, campusId);
                    ids = jdbc.queryForList("""
                        select r.id from workflow_request r
                         where r.campus_id = ? and r.status = 'PENDING' and r.requester_id <> ?
                           and not exists (select 1 from workflow_decision x where x.tenant_id = r.tenant_id and x.request_id = r.id and x.position = r.current_step and x.decider_id = ?)
                           and exists (select 1 from workflow_open_roles(r.tenant_id, r.id) ro
                                        where exists (select 1 from role_grant g where g.person_id = ? and g.role_key = ro and (g.valid_to is null or g.valid_to > now()))
                                           or workflow_delegator(r.tenant_id, ?, ro, r.campus_id, r.requester_id) is not null)
                         order by r.submitted_at limit 100
                        """, UUID.class, campusId, me, me, me, me);
                }
                case "all" -> {
                    require(jdbc, ctx, Permission.WORKFLOW_READ, campusId);
                    ids = jdbc.queryForList("select id from workflow_request where campus_id = ? order by submitted_at desc limit 200", UUID.class, campusId);
                }
                default -> throw ApiException.badRequest("invalid_view", "View must be mine, inbox or all.");
            }
            List<RequestView> out = new ArrayList<>();
            for (UUID id : ids) {
                out.add(request(jdbc, ctx, id));
            }
            return out;
        });
    }

    @PostMapping("/workflow-requests/{id}/decision")
    public RequestView decide(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody DecisionCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> r = jdbc.queryForList("select campus_id, requester_id, status, current_step, definition_id from workflow_request where id = ?", id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            requireDecider(jdbc, ctx, (UUID) r.get("campus_id"));
            if (ctx.actor().personId().equals(r.get("requester_id"))) {
                throw ApiException.forbidden("You cannot decide your own request.");
            }
            if (!"PENDING".equals(r.get("status"))) {
                throw new ApiException(HttpStatus.CONFLICT, "request_closed", "This request is already closed.");
            }
            if ("REJECTED".equals(req.decision()) && (req.note() == null || req.note().isBlank())) {
                throw ApiException.badRequest("note_required", "Say why the request is rejected.");
            }
            int step = (Integer) r.get("current_step");
            int steps = jdbc.queryForObject("select count(*) from workflow_step where definition_id = ?", Integer.class, r.get("definition_id"));
            if (jdbc.queryForObject("select count(*) from workflow_decision where request_id = ? and position = ? and decider_id = ?", Long.class, id, step, ctx.actor().personId()) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_decided", "You have already decided this step.");
            }
            try {
                jdbc.update("insert into workflow_decision (tenant_id, request_id, position, decider_id, decision, note) values (?, ?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, step, ctx.actor().personId(), req.decision(), req.note() == null || req.note().isBlank() ? null : req.note().trim());
            } catch (DataIntegrityViolationException e) {
                // Not the right role for this step: indistinguishable from not seeing the request at all.
                throw ApiException.notFound();
            }
            if ("REJECTED".equals(req.decision())) {
                jdbc.update("update workflow_request set status = 'REJECTED', closed_at = clock_timestamp() where id = ?", id);
            } else if (!Boolean.TRUE.equals(jdbc.queryForObject("select workflow_step_done(?, ?, ?)", Boolean.class, ctx.tenant().value(), id, step))) {
                // A step for all of several roles is still waiting for the others: nothing moves yet.
            } else if (step == steps) {
                jdbc.update("update workflow_request set status = 'APPROVED', closed_at = clock_timestamp() where id = ?", id);
            } else {
                jdbc.update("update workflow_request set current_step = ? where id = ?", step + 1, id);
            }
            String after = jdbc.queryForObject("select status from workflow_request where id = ?", String.class, id);
            if (!"PENDING".equals(after)) {
                settleLinked(jdbc, ctx, id, after, req.note());
                notifier.decided(jdbc, id, req.note());
            } else {
                notifier.waiting(jdbc, id);
            }
            audit.write(jdbc, ctx, "workflow.request_" + req.decision().toLowerCase(), "workflow_request", id.toString(), "SUCCESS", null, Map.of("step", step));
            return request(jdbc, ctx, id);
        });
    }

    @PostMapping("/workflow-requests/{id}/withdraw")
    public RequestView withdraw(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> r = jdbc.queryForList("select campus_id, requester_id from workflow_request where id = ?", id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            if (!ctx.actor().personId().equals(r.get("requester_id"))) {
                throw ApiException.notFound();
            }
            if (jdbc.update("update workflow_request set status = 'WITHDRAWN', closed_at = clock_timestamp() where id = ? and status = 'PENDING'", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "request_closed", "This request is already closed.");
            }
            settleLinked(jdbc, ctx, id, "WITHDRAWN", null);
            audit.write(jdbc, ctx, "workflow.request_withdrawn", "workflow_request", id.toString(), "SUCCESS", null, Map.of());
            return request(jdbc, ctx, id);
        });
    }

    @GetMapping("/workflow-requests/{id}")
    public RequestView one(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, id);
            return request(jdbc, ctx, id);
        });
    }

    // ---- supporting documents --------------------------------------------------------------------------------

    /** The requester adds supporting files while the request is open; everyone who may read the request may read them. */
    @PostMapping("/workflow-requests/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addFile(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> r = requireRead(jdbc, ctx, id);
            if (!ctx.actor().personId().equals(r.get("requester_id"))) {
                throw ApiException.notFound();
            }
            if (!"PENDING".equals(jdbc.queryForObject("select status from workflow_request where id = ?", String.class, id))) {
                throw new ApiException(HttpStatus.CONFLICT, "request_closed", "This request is closed and takes no more files.");
            }
            files.add(jdbc, ctx, "WORKFLOW_REQUEST", id, up);
            return files.list(jdbc, "WORKFLOW_REQUEST", id);
        });
    }

    @GetMapping("/workflow-requests/{id}/files")
    public List<AttachmentStore.FileView> fileList(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, id);
            return files.list(jdbc, "WORKFLOW_REQUEST", id);
        });
    }

    @GetMapping("/workflow-requests/{id}/files/{fileId}")
    public ResponseEntity<byte[]> file(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, id);
            return files.download(jdbc, ctx, "WORKFLOW_REQUEST", id, fileId);
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    /** Whoever raised the request, a person on a step's role, a delegate or a reader of the campus's requests may see it; anyone else is told nothing. */
    private Map<String, Object> requireRead(JdbcTemplate jdbc, RequestContext ctx, UUID id) {
        Map<String, Object> r = jdbc.queryForList("select campus_id, requester_id, definition_id from workflow_request where id = ?", id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
        UUID campusId = (UUID) r.get("campus_id");
        boolean mine = ctx.actor().personId().equals(r.get("requester_id"));
        boolean holdsRole = jdbc.queryForObject("""
            select count(*) from workflow_step s
              join lateral workflow_step_roles(s.tenant_id, s.definition_id, s.position) sr(role_key) on true
              join role_grant g on g.role_key = sr.role_key and g.person_id = ? and (g.valid_to is null or g.valid_to > now())
             where s.definition_id = ?
            """, Long.class, ctx.actor().personId(), r.get("definition_id")) > 0;
        boolean delegated = hasActiveDelegation(jdbc, ctx.actor().personId(), campusId);
        if (!mine && !delegated && !(holdsRole && allowed(jdbc, ctx, Permission.WORKFLOW_DECIDE, campusId)) && !allowed(jdbc, ctx, Permission.WORKFLOW_READ, campusId)) {
            throw ApiException.notFound();
        }
        return r;
    }


    /** A purchase or leave request linked to a closed workflow request follows its outcome; the database refuses any other route. */
    private void settleLinked(JdbcTemplate jdbc, RequestContext ctx, UUID workflowId, String outcome, String note) {
        String to = switch (outcome) { case "APPROVED" -> "APPROVED"; case "REJECTED" -> "REJECTED"; default -> "CANCELLED"; };
        List<UUID> linked = jdbc.queryForList("select id from purchase_request where workflow_request_id = ? and status = 'SUBMITTED'", UUID.class, workflowId);
        for (UUID purchaseId : linked) {
            try {
                jdbc.update("update purchase_request set status = ?, decided_by = ? where id = ?", to, ctx.actor().personId(), purchaseId);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("over budget")) {
                    throw new ApiException(HttpStatus.CONFLICT, "over_budget", "The budget does not have room for this purchase, so it cannot be approved.");
                }
                throw e;
            }
            jdbc.update("insert into purchase_event (tenant_id, request_id, from_status, to_status, note, actor_person_id) values (?, ?, 'SUBMITTED', ?, ?, ?)",
                ctx.tenant().value(), purchaseId, to, note == null || note.isBlank() ? null : note.trim(), ctx.actor().personId());
            audit.write(jdbc, ctx, "procurement." + to.toLowerCase(), "purchase_request", purchaseId.toString(), "SUCCESS", null, Map.of("viaWorkflow", true));
        }
        if (!"APPROVED".equals(outcome)) {
            for (UUID tripId : jdbc.queryForList("select id from trip where workflow_request_id = ? and status = 'PLANNED'", UUID.class, workflowId)) {
                jdbc.update("update trip set status = 'CANCELLED' where id = ?", tripId);
                audit.write(jdbc, ctx, "trip.cancelled", "trip", tripId.toString(), "SUCCESS", null, Map.of("viaWorkflow", true));
            }
        }
        for (UUID leaveId : jdbc.queryForList("select id from leave_request where workflow_request_id = ? and status = 'PENDING'", UUID.class, workflowId)) {
            try {
                jdbc.update("update leave_request set status = ?, decided_by = ?, decision_note = ? where id = ?", to, ctx.actor().personId(),
                    note == null || note.isBlank() ? null : note.trim(), leaveId);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("insufficient leave balance")) {
                    throw new ApiException(HttpStatus.CONFLICT, "insufficient_balance", "There is not enough leave balance, so this leave cannot be approved.");
                }
                throw e;
            }
            audit.write(jdbc, ctx, "hr.leave_" + to.toLowerCase(), "leave_request", leaveId.toString(), "SUCCESS", null, Map.of("viaWorkflow", true));
        }
    }

    /** Whoever holds the deciding permission here, or is standing in for someone who does right now. */
    private void requireDecider(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        if (!allowed(jdbc, ctx, Permission.WORKFLOW_DECIDE, campusId) && !hasActiveDelegation(jdbc, ctx.actor().personId(), campusId)) {
            throw ApiException.notFound();
        }
    }

    private boolean hasActiveDelegation(JdbcTemplate jdbc, UUID person, UUID campusId) {
        return jdbc.queryForObject("""
            select count(*) from workflow_delegation where delegate_id = ? and campus_id = ? and revoked_at is null
               and starts_at <= clock_timestamp() and ends_at > clock_timestamp()
            """, Long.class, person, campusId) > 0;
    }

    private boolean allowed(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        return authz.check(jdbc, ctx, permission, Resource.ordinary("workflow", null, access.campusPath(jdbc, ctx, campusId), null)).allowed();
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("workflow", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private ChainView chain(JdbcTemplate jdbc, UUID id) {
        List<StepView> steps = jdbc.query("select position, role_key, label, mode, id from workflow_step where definition_id = ? order by position",
            (rs, i) -> new StepView(rs.getInt(1), rs.getString(2), rs.getString(3), null, null, null, null, rs.getString(4),
                jdbc.queryForList("select role_key from workflow_step_role where step_id = ? order by role_key", String.class, rs.getObject(5, UUID.class)), List.of()), id);
        return jdbc.query("""
            select d.id, d.chain_key, d.version, d.name, d.status, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, ''))
              from workflow_definition d left join person p on p.tenant_id = d.tenant_id and p.id = d.escalate_to where d.id = ?
            """,
            (rs, i) -> new ChainView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getString(5), steps,
                rs.getString(6) == null || rs.getString(6).isBlank() ? null : rs.getString(6)), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private RequestView request(JdbcTemplate jdbc, RequestContext ctx, UUID id) {
        List<StepView> steps = new ArrayList<>();
        List<Map<String, Object>> stepRows = jdbc.queryForList("""
            select s.position, s.role_key, s.label, s.mode, s.id from workflow_request r join workflow_step s on s.tenant_id = r.tenant_id and s.definition_id = r.definition_id
             where r.id = ? order by s.position
            """, id);
        for (Map<String, Object> row : stepRows) {
            int position = ((Number) row.get("position")).intValue();
            List<DecisionLine> lines = jdbc.query("""
                select d.role_key, d.decision, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, ''))
                       || case when d.delegated_by is null then '' else ' (standing in for ' || trim(coalesce(dp.given_name, '') || ' ' || coalesce(dp.family_name, '')) || ')' end,
                       d.note, d.decided_at
                  from workflow_decision d join person p on p.tenant_id = d.tenant_id and p.id = d.decider_id
                       left join person dp on dp.tenant_id = d.tenant_id and dp.id = d.delegated_by
                 where d.request_id = ? and d.position = ? order by d.decided_at
                """, (rs, i) -> new DecisionLine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, OffsetDateTime.class)), id, position);
            DecisionLine last = lines.isEmpty() ? null : lines.get(lines.size() - 1);
            steps.add(new StepView(position, (String) row.get("role_key"), (String) row.get("label"), last == null ? null : last.decision(),
                last == null ? null : last.decidedBy(), last == null ? null : last.note(), last == null ? null : last.decidedAt(), (String) row.get("mode"),
                jdbc.queryForList("select role_key from workflow_step_role where step_id = ? order by role_key", String.class, row.get("id")), lines));
        }
        return jdbc.query("""
            select r.id, d.name, d.version, r.subject, r.details, r.status, r.current_step,
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), r.requester_id, r.submitted_at, r.closed_at
              from workflow_request r join workflow_definition d on d.tenant_id = r.tenant_id and d.id = r.definition_id
                   join person p on p.tenant_id = r.tenant_id and p.id = r.requester_id
             where r.id = ?
            """, (rs, i) -> {
            String status = rs.getString(6);
            int current = rs.getInt(7);
            String waiting = "PENDING".equals(status) ? steps.stream().filter(s -> s.position() == current).map(StepView::label).findFirst().orElse(null) : null;
            return new RequestView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getString(5), status, current, waiting,
                rs.getString(8), ctx.actor().personId().equals(rs.getObject(9, UUID.class)), rs.getObject(10, OffsetDateTime.class),
                rs.getObject(11, OffsetDateTime.class), steps);
        }, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }
}
