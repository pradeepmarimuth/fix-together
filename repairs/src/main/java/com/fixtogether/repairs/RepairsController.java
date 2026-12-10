package com.fixtogether.repairs;

import static com.fixtogether.common.ApiSupport.requiredText;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/repairs")
class RepairsController {
    private static final Set<String> CATEGORIES = Set.of("Plumbing", "Electrical", "Appliance", "General");
    private static final RowMapper<Repair> REPAIR = (rs, row) -> new Repair(
            rs.getLong("id"), rs.getString("resident_email"), rs.getString("resident_name"),
            rs.getString("building"), rs.getString("unit_number"), rs.getString("category"),
            rs.getString("description"), rs.getTimestamp("created_at").toInstant());

    private final JdbcClient db;

    RepairsController(JdbcClient db) {
        this.db = db;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('RESIDENT')")
    Repair submit(@AuthenticationPrincipal Jwt resident, @RequestBody NewRepair input) {
        String category = requiredText(input.category(), 20, "Category");
        if (!CATEGORIES.contains(category)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a repair category.");
        }
        var key = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO repair_requests (resident_email, resident_name, building, unit_number, category, description)
                VALUES (:email, :name, :building, :unit, :category, :description)
                """)
                .param("email", resident.getSubject()).param("name", resident.getClaimAsString("name"))
                .param("building", resident.getClaimAsString("building"))
                .param("unit", requiredText(input.unitNumber(), 20, "Apartment"))
                .param("category", category).param("description", requiredText(input.description(), 500, "Description"))
                .update(key, "id");

        return db.sql("SELECT * FROM repair_requests WHERE id = :id")
                .param("id", key.getKey().longValue()).query(REPAIR).single();
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('COORDINATOR', 'RESIDENT')")
    List<Repair> list(@AuthenticationPrincipal Jwt user) {
        if (user.getClaimAsStringList("roles").contains("COORDINATOR")) {
            return db.sql("SELECT * FROM repair_requests ORDER BY id DESC").query(REPAIR).list();
        }
        return db.sql("SELECT * FROM repair_requests WHERE resident_email = :email ORDER BY id DESC")
                .param("email", user.getSubject()).query(REPAIR).list();
    }

    @PostMapping("/lookup")
    @PreAuthorize("hasRole('COORDINATOR')")
    List<Repair> lookup(@RequestBody List<Long> ids) {
        if (ids.isEmpty() || ids.size() > 12 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide between 1 and 12 valid request IDs.");
        }
        return db.sql("SELECT * FROM repair_requests WHERE id IN (:ids)")
                .param("ids", ids).query(REPAIR).list();
    }

    record NewRepair(String unitNumber, String category, String description) {}
    record Repair(long id, String residentEmail, String residentName, String building, String unitNumber,
                  String category, String description, Instant createdAt) {}
}
