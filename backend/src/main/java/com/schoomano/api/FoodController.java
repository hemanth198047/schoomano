package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Array;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M22 food and nutrition. The kitchen publishes a menu per day and meal with its allergens, records dietary needs of
 * children (allergens to avoid, vegetarian and so on) and records who was served. A child is never recorded as served a
 * meal containing an allergen they avoid: the database refuses it. Dietary needs are visible only to people who manage food
 * at the child's campus; teachers and the principal see the menu, never the children's needs. Needs are audited when read.
 */
@RestController
@RequestMapping("/api/v1")
public class FoodController {

    static final Set<String> ALLERGENS = Set.of("GLUTEN", "DAIRY", "EGG", "PEANUT", "TREE_NUT", "SOY", "FISH", "SHELLFISH", "SESAME", "MUSTARD");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;

    public FoodController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record MenuPut(@NotNull LocalDate date, @NotNull @Pattern(regexp = "BREAKFAST|LUNCH|SNACK|DINNER") String meal,
                          @NotNull @Size(min = 2, max = 500) String dishes, List<String> allergens) { }

    public record MenuView(UUID id, LocalDate date, String meal, String dishes, List<String> allergens, int served) { }

    public record NeedPut(List<String> avoid, @NotNull @Pattern(regexp = "NONE|VEG|VEGAN|JAIN") String diet, @Size(max = 300) String note) { }

    public record NeedView(UUID studentId, String student, List<String> avoid, String diet, String note) { }

    public record Serve(@NotNull UUID studentId) { }

    public record Served(UUID menuId, UUID studentId) { }

    @GetMapping("/campuses/{campusId}/food/menu")
    public List<MenuView> menu(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(required = false) LocalDate from,
                               @RequestParam(defaultValue = "7") int days) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FOOD_READ, campusId);
            LocalDate start = from == null ? LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")) : from;
            return menus(jdbc, "m.campus_id = ? and m.menu_date >= ? and m.menu_date < ?", campusId, start, start.plusDays(Math.max(1, Math.min(days, 31))));
        });
    }

    /** Sets what is served for a day and meal; sending it again replaces the dishes. Allergens can be added, not removed, once meals are served. */
    @PutMapping("/campuses/{campusId}/food/menu")
    public MenuView put(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody MenuPut req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FOOD_MANAGE, campusId);
            String[] allergens = checked(req.allergens());
            try {
                UUID id = jdbc.queryForObject("""
                    insert into meal_menu (tenant_id, campus_id, menu_date, meal, dishes, allergens, created_by) values (?, ?, ?, ?, ?, ?, ?)
                    on conflict (tenant_id, campus_id, menu_date, meal) do update set dishes = excluded.dishes, allergens = excluded.allergens, updated_at = now()
                    returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.date(), req.meal(), req.dishes().trim(), allergens, ctx.actor().personId());
                audit.write(jdbc, ctx, "food.menu_set", "meal_menu", id.toString(), "SUCCESS", null, Map.of());
                return menus(jdbc, "m.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "allergen_locked", "Meals were already served from this menu, so allergens can only be added.");
            }
        });
    }

    /** Children at the campus with a recorded need. */
    @GetMapping("/campuses/{campusId}/food/needs")
    public List<NeedView> needs(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FOOD_MANAGE, campusId);
            List<NeedView> list = jdbc.query("""
                select n.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), n.avoid, n.diet, n.note
                  from student_meal_need n join person p on p.tenant_id = n.tenant_id and p.id = n.student_person_id
                 where exists (select 1 from student_enrollment e where e.tenant_id = n.tenant_id and e.student_person_id = n.student_person_id
                                and e.campus_id = ? and e.status = 'ENROLLED')
                 order by 2
                """, (rs, i) -> need(rs), campusId);
            audit.write(jdbc, ctx, "food.needs_listed", "campus", campusId.toString(), "SUCCESS", null, Map.of("count", String.valueOf(list.size())));
            return list;
        });
    }

    @PutMapping("/students/{studentId}/meal-needs")
    public NeedView setNeed(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody NeedPut req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudent(jdbc, ctx, studentId);
            String[] avoid = checked(req.avoid());
            String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
            jdbc.update("""
                insert into student_meal_need (tenant_id, student_person_id, avoid, diet, note, updated_by) values (?, ?, ?, ?, ?, ?)
                on conflict (tenant_id, student_person_id) do update set avoid = excluded.avoid, diet = excluded.diet, note = excluded.note,
                  updated_by = excluded.updated_by, updated_at = now()
                """, ctx.tenant().value(), studentId, avoid, req.diet(), note, ctx.actor().personId());
            audit.write(jdbc, ctx, "food.need_set", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query("""
                select n.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), n.avoid, n.diet, n.note
                  from student_meal_need n join person p on p.tenant_id = n.tenant_id and p.id = n.student_person_id where n.student_person_id = ?
                """, (rs, i) -> need(rs), studentId).get(0);
        });
    }

    /** Children at the campus who must not be served this menu's meal. */
    @GetMapping("/food/menu/{menuId}/clashes")
    public List<NeedView> clashes(RequestContext ctx, @PathVariable UUID menuId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOf(jdbc, menuId);
            require(jdbc, ctx, Permission.FOOD_MANAGE, campusId);
            List<NeedView> list = jdbc.query("""
                select n.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), n.avoid, n.diet, n.note
                  from meal_menu m join student_meal_need n on n.tenant_id = m.tenant_id and n.avoid && m.allergens
                       join person p on p.tenant_id = n.tenant_id and p.id = n.student_person_id
                 where m.id = ? and exists (select 1 from student_enrollment e where e.tenant_id = n.tenant_id and e.student_person_id = n.student_person_id
                                             and e.campus_id = m.campus_id and e.status = 'ENROLLED')
                 order by 2
                """, (rs, i) -> need(rs), menuId);
            audit.write(jdbc, ctx, "food.clashes_listed", "meal_menu", menuId.toString(), "SUCCESS", null, Map.of("count", String.valueOf(list.size())));
            return list;
        });
    }

    @PostMapping("/food/menu/{menuId}/servings")
    @ResponseStatus(HttpStatus.CREATED)
    public Served serve(RequestContext ctx, @PathVariable UUID menuId, @Valid @RequestBody Serve req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOf(jdbc, menuId);
            require(jdbc, ctx, Permission.FOOD_MANAGE, campusId);
            try {
                jdbc.update("insert into meal_serving (tenant_id, menu_id, student_person_id, served_by) values (?, ?, ?, ?)",
                    ctx.tenant().value(), menuId, req.studentId(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("allergen clash")) {
                    audit.write(jdbc, ctx, "food.serving_refused", "meal_menu", menuId.toString(), "DENIED", "allergen", Map.of("studentId", req.studentId().toString()));
                    throw new ApiException(HttpStatus.CONFLICT, "allergen_clash", "This child must not be served this meal.");
                }
                if (m.contains("not enrolled")) {
                    throw ApiException.badRequest("not_enrolled", "That child is not enrolled at this campus.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "already_served", "This child is already recorded for this meal.");
            }
            return new Served(menuId, req.studentId());
        });
    }

    private static NeedView need(java.sql.ResultSet rs) throws java.sql.SQLException {
        Array a = rs.getArray(3);
        List<String> avoid = a == null ? List.of() : Arrays.stream((Object[]) a.getArray()).map(String::valueOf).toList();
        return new NeedView(rs.getObject(1, UUID.class), rs.getString(2), avoid, rs.getString(4), rs.getString(5));
    }

    private static String[] checked(List<String> codes) {
        List<String> list = codes == null ? List.of() : codes.stream().distinct().toList();
        if (!ALLERGENS.containsAll(list)) {
            throw ApiException.badRequest("unknown_allergen", "Allergens are: " + String.join(", ", ALLERGENS.stream().sorted().toList()) + ".");
        }
        return list.toArray(new String[0]);
    }

    private UUID campusOf(JdbcTemplate jdbc, UUID menuId) {
        return jdbc.query("select campus_id from meal_menu where id = ?", (rs, i) -> rs.getObject(1, UUID.class), menuId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("food", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void requireStudent(JdbcTemplate jdbc, RequestContext ctx, UUID studentId) {
        var path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
        authz.requireOrNotFound(jdbc, ctx, Permission.FOOD_MANAGE, Resource.ordinary("food_need", studentId, path, studentId));
    }

    private List<MenuView> menus(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("""
            select m.id, m.menu_date, m.meal, m.dishes, m.allergens,
                   (select count(*) from meal_serving s where s.tenant_id = m.tenant_id and s.menu_id = m.id)
              from meal_menu m where """ + " " + where + """
             order by m.menu_date, case m.meal when 'BREAKFAST' then 1 when 'LUNCH' then 2 when 'SNACK' then 3 else 4 end
            """, (rs, i) -> {
                Array a = rs.getArray(5);
                List<String> al = a == null ? List.of() : Arrays.stream((Object[]) a.getArray()).map(String::valueOf).toList();
                return new MenuView(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3), rs.getString(4), al, rs.getInt(6));
            }, args);
    }
}
