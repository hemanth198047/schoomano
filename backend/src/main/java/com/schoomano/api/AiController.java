package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.config.ConfigResolver;
import com.schoomano.domain.config.ResolvedConfig;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.AiProvider;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M28 optional AI assistance. Off unless the school publishes the flag "flag.ai.enabled" as true, and then only for staff who
 * hold AI_USE. The assistant is handed only the text the person typed (never a student's record); the typed text is not kept,
 * only its length; every request is audited. A draft is a suggestion the person accepts or discards. Nothing else in the
 * product calls this, so every workflow works with it off.
 */
@RestController
@RequestMapping("/api/v1/ai")
public class AiController {

    static final String FLAG = "flag.ai.enabled";

    private static final Map<String, String> INSTRUCTIONS = Map.of(
        "NOTICE_DRAFT", "Write a short, polite school notice for parents from these points. Do not add facts that are not in the points.",
        "COMMENT_DRAFT", "Write a short, kind and specific report-card comment from the teacher's own notes. Do not add facts that are not in the notes.",
        "SHORTEN", "Shorten this text and keep its meaning. Do not add facts.");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AiProvider provider;
    private final ScopeDirectory scopes;

    public AiController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AiProvider provider, ScopeDirectory scopes) {
        this.scopes = scopes;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.provider = provider;
    }

    public record Status(boolean enabled, boolean providerConnected) { }

    public record Ask(@NotNull @Pattern(regexp = "NOTICE_DRAFT|COMMENT_DRAFT|SHORTEN") String kind, @NotBlank @Size(max = 4000) String text) { }

    public record Suggestion(UUID id, String kind, String output, String status, OffsetDateTime createdAt) { }

    @GetMapping("/status")
    public Status status(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(ctx, jdbc);
            return new Status(enabled(jdbc, ctx), provider.configured());
        });
    }

    @PostMapping("/suggestions")
    @ResponseStatus(HttpStatus.CREATED)
    public Suggestion ask(RequestContext ctx, @Valid @RequestBody Ask req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(ctx, jdbc);
            if (!enabled(jdbc, ctx)) {
                throw new ApiException(HttpStatus.CONFLICT, "ai_off", "AI assistance is switched off for this school.");
            }
            if (!provider.configured()) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "no_provider", "No AI service is connected. Everything else works without it.");
            }
            String text = req.text().trim();
            String out = provider.complete(INSTRUCTIONS.get(req.kind()), text).map(String::trim).filter(s -> !s.isEmpty())
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_GATEWAY, "no_draft", "The assistant did not give a draft. Try again or write it yourself."));
            if (out.length() > 8000) {
                out = out.substring(0, 8000);
            }
            UUID id = jdbc.queryForObject("insert into ai_suggestion (tenant_id, requested_by, kind, input_chars, output) values (?, ?, ?, ?, ?) returning id",
                UUID.class, ctx.tenant().value(), ctx.actor().personId(), req.kind(), text.length(), out);
            audit.write(jdbc, ctx, "ai.suggested", "ai_suggestion", id.toString(), "SUCCESS", null, Map.of("kind", req.kind(), "inputChars", String.valueOf(text.length())));
            return one(jdbc, id);
        });
    }

    @GetMapping("/suggestions")
    public List<Suggestion> mine(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(ctx, jdbc);
            return jdbc.query("select id, kind, output, status, created_at from ai_suggestion where requested_by = ? order by created_at desc limit 50",
                (rs, i) -> new Suggestion(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, OffsetDateTime.class)),
                ctx.actor().personId());
        });
    }

    @PostMapping("/suggestions/{id}/accept")
    public Suggestion accept(RequestContext ctx, @PathVariable UUID id) {
        return decide(ctx, id, "ACCEPTED");
    }

    @PostMapping("/suggestions/{id}/discard")
    public Suggestion discard(RequestContext ctx, @PathVariable UUID id) {
        return decide(ctx, id, "DISCARDED");
    }

    private Suggestion decide(RequestContext ctx, UUID id, String status) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(ctx, jdbc);
            jdbc.query("select 1 from ai_suggestion where id = ? and requested_by = ?", (rs, i) -> 1, id, ctx.actor().personId())
                .stream().findFirst().orElseThrow(ApiException::notFound);
            int n = jdbc.update("update ai_suggestion set status = ?, decided_at = now() where id = ? and status = 'SUGGESTED'", status, id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_decided", "You have already decided on this draft.");
            }
            audit.write(jdbc, ctx, "ai." + status.toLowerCase(), "ai_suggestion", id.toString(), "SUCCESS", null, Map.of());
            return one(jdbc, id);
        });
    }

    private Suggestion one(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select id, kind, output, status, created_at from ai_suggestion where id = ?",
            (rs, i) -> new Suggestion(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, OffsetDateTime.class)), id).get(0);
    }

    /** Staff are scoped to a campus or the group; the assistant is a school-wide tool, so any scope the person holds is enough. */
    private void require(RequestContext ctx, JdbcTemplate jdbc) {
        for (var grant : ctx.actor().grants()) {
            try {
                ScopePath path = scopes.forNode(jdbc, ctx.tenant(), grant.scope());
                if (authz.check(jdbc, ctx, Permission.AI_USE, Resource.ordinary("ai", null, path, null)).allowed()) {
                    return;
                }
            } catch (ApiException e) {
                // a scope the assistant does not use
            }
        }
        throw ApiException.notFound();
    }

    private boolean enabled(JdbcTemplate jdbc, RequestContext ctx) {
        return ConfigResolver.resolve(ConfigController.entries(jdbc, FLAG), FLAG, ScopePath.group(ctx.tenant()), Instant.now())
            .map(ResolvedConfig::valueJson).map("true"::equals).orElse(false);
    }
}
