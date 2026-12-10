package com.fixtogether.bookings;

import static com.fixtogether.common.ApiSupport.requiredText;

import java.net.http.HttpClient;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/bookings")
class BookingsController {
    private static final String APPOINTMENTS = """
            SELECT v.id AS visit_id, v.building, v.category, v.technician_name, v.technician_email,
                   a.repair_id, a.resident_name, a.unit_number, a.description, a.fee_share_paise,
                   a.starts_at, a.ends_at, v.callout_fee_paise, a.accepted_at, v.confirmed_at
            FROM visits v JOIN appointments a ON a.visit_id = v.id
            """;
    private static final RowMapper<Appointment> APPOINTMENT = (rs, row) -> new Appointment(
            rs.getLong("visit_id"), rs.getLong("repair_id"), rs.getString("building"), rs.getString("category"),
            rs.getString("technician_name"), rs.getString("resident_name"), rs.getString("unit_number"),
            rs.getString("description"), rs.getTimestamp("starts_at").toInstant(),
            rs.getTimestamp("ends_at").toInstant(), rs.getInt("fee_share_paise"), rs.getInt("callout_fee_paise"),
            rs.getTimestamp("accepted_at") != null, rs.getTimestamp("confirmed_at") != null);

    private final JdbcClient db;
    private final TransactionTemplate transaction;
    private final RestClient client;
    private final String repairsUrl;
    private final String identityUrl;

    BookingsController(JdbcClient db, TransactionTemplate transaction,
                       @Value("${fix.repairs-url}") String repairsUrl,
                       @Value("${fix.identity-url}") String identityUrl) {
        this.db = db;
        this.transaction = transaction;
        this.repairsUrl = repairsUrl;
        this.identityUrl = identityUrl;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('RESIDENT', 'TECHNICIAN', 'COORDINATOR')")
    List<Appointment> list(@AuthenticationPrincipal Jwt user) {
        String order = " ORDER BY a.starts_at, a.repair_id";
        List<String> roles = user.getClaimAsStringList("roles");
        if (roles.contains("COORDINATOR")) {
            return db.sql(APPOINTMENTS + order).query(APPOINTMENT).list();
        }
        String filter = roles.contains("TECHNICIAN") ? " WHERE v.technician_email = :email AND v.confirmed_at IS NOT NULL"
                : " WHERE a.resident_email = :email";
        return db.sql(APPOINTMENTS + filter + order).param("email", user.getSubject()).query(APPOINTMENT).list();
    }

    @PostMapping("/{repairId}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('RESIDENT')")
    @Transactional
    void accept(@AuthenticationPrincipal Jwt resident, @PathVariable long repairId) {
        long visitId = db.sql("""
                SELECT visit_id FROM appointments WHERE repair_id = :repair AND resident_email = :resident
                """)
                .param("repair", repairId).param("resident", resident.getSubject()).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Your proposed slot could not be found."));
        Instant startsAt = db.sql("SELECT starts_at FROM visits WHERE id = :id FOR UPDATE")
                .param("id", visitId).query((rs, row) -> rs.getTimestamp(1).toInstant()).single();
        List<Long> pending = db.sql("""
                SELECT repair_id FROM appointments WHERE visit_id = :id AND accepted_at IS NULL FOR UPDATE
                """).param("id", visitId).query(Long.class).list();
        if (!pending.contains(repairId)) {
            return;
        }
        if (!startsAt.isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This visit's start time has passed.");
        }
        db.sql("UPDATE appointments SET accepted_at = UTC_TIMESTAMP(6) WHERE repair_id = :repair")
                .param("repair", repairId).update();
        if (pending.size() == 1) {
            db.sql("UPDATE visits SET confirmed_at = UTC_TIMESTAMP(6) WHERE id = :id").param("id", visitId).update();
        }
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('COORDINATOR')")
    List<Appointment> schedule(@AuthenticationPrincipal Jwt coordinator, @RequestBody NewVisit input) {
        List<Long> ids = input.repairIds();
        if (ids == null || ids.size() < 2 || ids.size() > 12
                || ids.stream().anyMatch(id -> id == null || id <= 0) || new HashSet<>(ids).size() != ids.size()) {
            throw badRequest("Select between 2 and 12 different repair requests.");
        }
        if (input.startsAt() == null || !input.startsAt().isAfter(Instant.now())
                || input.startsAt().isAfter(Instant.now().plus(365, ChronoUnit.DAYS))) {
            throw badRequest("Choose a start time within the next year.");
        }
        if (input.minutesPerApartment() == null || input.minutesPerApartment() < 15
                || input.minutesPerApartment() > 120) {
            throw badRequest("Allow 15 to 120 minutes per apartment.");
        }
        if (input.calloutFeePaise() == null || input.calloutFeePaise() < 0 || input.calloutFeePaise() > 10_000_000) {
            throw badRequest("Enter a call-out fee between ₹0 and ₹1,00,000.");
        }
        String email = requiredText(input.technicianEmail(), 120, "Technician");
        List<Repair> repairs;
        List<Technician> technicians;
        try {
            repairs = client.post().uri(repairsUrl + "/api/repairs/lookup")
                    .headers(headers -> headers.setBearerAuth(coordinator.getTokenValue())).body(ids)
                    .retrieve().body(new ParameterizedTypeReference<>() {});
            technicians = client.get().uri(identityUrl + "/api/auth/technicians")
                    .headers(headers -> headers.setBearerAuth(coordinator.getTokenValue()))
                    .retrieve().body(new ParameterizedTypeReference<>() {});
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not check the requests or technician. Try again.");
        }
        if (repairs == null || repairs.size() != ids.size()) {
            throw badRequest("One or more repair requests could not be found.");
        }
        Repair first = repairs.getFirst();
        if (repairs.stream().anyMatch(repair -> !repair.building().equals(first.building())
                || !repair.category().equals(first.category()))) {
            throw badRequest("All requests must be for the same building and category.");
        }
        if (technicians == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not load the technicians. Try again.");
        }
        Technician technician = technicians.stream().filter(person -> person.email().equals(email)).findFirst()
                .orElseThrow(() -> badRequest("Select an available technician account."));
        var byId = new HashMap<Long, Repair>();
        repairs.forEach(repair -> byId.put(repair.id(), repair));
        List<Repair> ordered = ids.stream().map(byId::get).toList();
        try {
            return transaction.execute(status -> saveVisit(input, ordered, technician));
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A selected request already has a visit. Refresh the requests.");
        }
    }

    private List<Appointment> saveVisit(NewVisit input, List<Repair> repairs, Technician technician) {
        Repair first = repairs.getFirst();
        Instant start = input.startsAt().truncatedTo(ChronoUnit.MICROS);
        Duration slotLength = Duration.ofMinutes(input.minutesPerApartment());
        Instant end = start.plus(slotLength.multipliedBy(repairs.size()));

        // The MySQL write lock serializes competing visits for the same technician.
        db.sql("INSERT INTO technician_schedule (email) VALUES (:email) ON DUPLICATE KEY UPDATE email = email")
                .param("email", technician.email()).update();
        boolean overlapping = db.sql("""
                SELECT EXISTS(SELECT 1 FROM visits
                    WHERE technician_email = :email AND starts_at < :endsAt AND ends_at > :startsAt)
                """)
                .param("email", technician.email()).param("startsAt", Timestamp.from(start))
                .param("endsAt", Timestamp.from(end)).query(Boolean.class).single();
        if (overlapping) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The technician is already booked during this visit.");
        }
        var key = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO visits (technician_email, technician_name, building, category, starts_at, ends_at, callout_fee_paise)
                VALUES (:email, :name, :building, :category, :startsAt, :endsAt, :fee)
                """)
                .param("email", technician.email()).param("name", technician.name())
                .param("building", first.building()).param("category", first.category())
                .param("startsAt", Timestamp.from(start)).param("endsAt", Timestamp.from(end))
                .param("fee", input.calloutFeePaise()).update(key, "id");
        long visitId = key.getKey().longValue();

        int share = input.calloutFeePaise() / repairs.size();
        int remainder = input.calloutFeePaise() % repairs.size();
        for (int position = 0; position < repairs.size(); position++) {
            Repair repair = repairs.get(position);
            Instant slotStart = start.plus(slotLength.multipliedBy(position));
            db.sql("""
                    INSERT INTO appointments
                    (repair_id, visit_id, resident_email, resident_name, unit_number, description, starts_at, ends_at, fee_share_paise)
                    VALUES (:repair, :visit, :email, :name, :unit, :description, :startsAt, :endsAt, :share)
                    """)
                    .param("repair", repair.id()).param("visit", visitId)
                    .param("email", repair.residentEmail()).param("name", repair.residentName())
                    .param("unit", repair.unitNumber()).param("description", repair.description())
                    .param("startsAt", Timestamp.from(slotStart)).param("endsAt", Timestamp.from(slotStart.plus(slotLength)))
                    .param("share", share + (position < remainder ? 1 : 0)).update();
        }
        return db.sql(APPOINTMENTS + " WHERE v.id = :id ORDER BY a.starts_at")
                .param("id", visitId).query(APPOINTMENT).list();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    record NewVisit(List<Long> repairIds, String technicianEmail, Instant startsAt, Integer minutesPerApartment,
                    Integer calloutFeePaise) {}
    record Technician(String email, String name) {}
    record Repair(long id, String residentEmail, String residentName, String building, String unitNumber,
                  String category, String description) {}
    record Appointment(long visitId, long repairId, String building, String category, String technicianName,
                       String residentName, String unitNumber, String description, Instant startsAt,
                       Instant endsAt, int feeSharePaise, int calloutFeePaise, boolean accepted, boolean confirmed) {}
}
