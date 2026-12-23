package vn.edu.se10.bluemoon.equipment.application;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import vn.edu.se10.bluemoon.billing.api.PageResponse;
import vn.edu.se10.bluemoon.common.audit.AuditService;
import vn.edu.se10.bluemoon.common.error.*;
import vn.edu.se10.bluemoon.equipment.api.EquipmentController.Booking;
import vn.edu.se10.bluemoon.equipment.api.EquipmentController.Equipment;
import vn.edu.se10.bluemoon.equipment.api.EquipmentController.EquipmentSlots;
import vn.edu.se10.bluemoon.equipment.persistence.EquipmentStore;
import vn.edu.se10.bluemoon.identity.application.AuthenticatedUser;

/** V2-41 (D51): ca mượn một giờ tròn theo giờ Việt Nam. */
@Service
public class EquipmentService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Duration MAX_AHEAD = Duration.ofDays(7);
    private static final int MAX_UPCOMING = 2;

    private final EquipmentStore store;
    private final AuditService audit;
    private final Clock clock;

    public EquipmentService(EquipmentStore store, AuditService audit, Clock clock) {
        this.store = store;
        this.audit = audit;
        this.clock = clock;
    }

    public void admin(AuthenticatedUser user) {
        if (!"ADMIN".equals(user.role())) throw new ForbiddenException("FORBIDDEN");
    }

    public long household(AuthenticatedUser user) {
        if (!"RESIDENT".equals(user.role())) throw new ForbiddenException("FORBIDDEN");
        if (user.householdId() == null) throw new ForbiddenException("HOUSEHOLD_REQUIRED");
        return user.householdId();
    }

    @Transactional
    public Equipment create(AuthenticatedUser user, JsonNode body) {
        admin(user);
        requireFields(body, Set.of("name"));
        JsonNode node = body.get("name");
        if (node == null || !node.isString()) throw new BadRequestException("VALIDATION");
        String name = node.asString().strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 100) throw new BadRequestException("VALIDATION");
        long id;
        try {
            id = store.insertEquipment(name);
        } catch (DuplicateKeyException ex) {
            throw new ConflictException("EQUIPMENT_NAME_EXISTS");
        }
        audit.record(user.userId(), "EQUIPMENT_CREATED", "Equipment", Long.toString(id), null);
        return store.findEquipment(id);
    }

    @Transactional(readOnly = true)
    public List<Equipment> all(AuthenticatedUser user) {
        admin(user);
        return store.allEquipment();
    }

    @Transactional
    public Equipment stop(AuthenticatedUser user, long id) {
        admin(user);
        boolean stopped = store.lockEquipment(id).orElseThrow(() -> new NotFoundException("EQUIPMENT_NOT_FOUND"));
        if (stopped || store.stop(id, now()) == 0) throw new ConflictException("EQUIPMENT_STOPPED");
        audit.record(user.userId(), "EQUIPMENT_STOPPED", "Equipment", Long.toString(id), null);
        return store.findEquipment(id);
    }

    @Transactional(readOnly = true)
    public List<EquipmentSlots> slots(AuthenticatedUser user, String date) {
        household(user);
        if (date == null || !date.matches("2\\d{3}-\\d{2}-\\d{2}")) throw new BadRequestException("INVALID_FILTER");
        LocalDate day;
        try {
            day = LocalDate.parse(date);
        } catch (DateTimeParseException ex) {
            throw new BadRequestException("INVALID_FILTER");
        }
        return store.slots(day.atStartOfDay(ZONE).toInstant(), day.plusDays(1).atStartOfDay(ZONE).toInstant());
    }

    @Transactional
    public Booking book(AuthenticatedUser user, JsonNode body) {
        long household = household(user);
        requireFields(body, Set.of("equipmentId", "slotStart"));
        JsonNode idNode = body.get("equipmentId");
        JsonNode slotNode = body.get("slotStart");
        if (idNode == null || !idNode.isIntegralNumber() || !idNode.canConvertToLong() || idNode.asLong() <= 0
                || slotNode == null || !slotNode.isString()) {
            throw new BadRequestException("VALIDATION");
        }
        long equipmentId = idNode.asLong();
        Instant now = now();
        Instant slot = slot(slotNode.asString(), now);

        // Khóa hộ rồi mới khóa món; phép đọc thường đầu tiên (đếm trần) phải nằm sau hai khóa (REPEATABLE READ).
        // Thứ tự khóa chung với FeedbackService: households rồi users (S qua FK audit).
        if (!"ACTIVE".equals(store.lockHousehold(household))) throw new ConflictException("HOUSEHOLD_INACTIVE");
        if (store.lockEquipment(equipmentId).orElseThrow(() -> new NotFoundException("EQUIPMENT_NOT_FOUND"))) {
            throw new ConflictException("EQUIPMENT_STOPPED");
        }
        if (store.countUpcoming(household, now) >= MAX_UPCOMING) throw new ConflictException("EQUIPMENT_BOOKING_LIMIT_EXCEEDED");
        long id;
        try {
            id = store.insertBooking(equipmentId, household, slot, now);
        } catch (DuplicateKeyException ex) {
            throw new ConflictException("EQUIPMENT_SLOT_TAKEN");
        }
        audit(user, "EQUIPMENT_BOOKED", id, household, equipmentId);
        return store.findBooking(id, household).orElseThrow();
    }

    @Transactional(readOnly = true)
    public PageResponse<Booking> bookings(AuthenticatedUser user, boolean resident, int page, int size) {
        Long household = null;
        if (resident) household = household(user);
        else admin(user);
        if (page < 0 || size < 1 || size > 100) throw new BadRequestException("INVALID_FILTER");
        long count = store.countBookings(household);
        return new PageResponse<>(store.bookings(household, page, size), page, size, count, (int) ((count + size - 1) / size));
    }

    @Transactional
    public Booking cancel(AuthenticatedUser user, long id) {
        long household = household(user);
        Booking booking = active(id, household);
        if (!now().isBefore(booking.slotStart())) throw new ConflictException("EQUIPMENT_SLOT_STARTED");
        if (store.cancel(id) == 0) throw new ConflictException("EQUIPMENT_BOOKING_NOT_ACTIVE");
        audit(user, "EQUIPMENT_BOOKING_CANCELLED", id, household, booking.equipmentId());
        return store.findBooking(id, household).orElseThrow();
    }

    @Transactional
    public Booking giveBack(AuthenticatedUser user, long id) {
        admin(user);
        Booking booking = active(id, null);
        Instant now = now();
        if (now.isBefore(booking.slotStart())) throw new ConflictException("EQUIPMENT_SLOT_NOT_STARTED");
        if (store.giveBack(id, now) == 0) throw new ConflictException("EQUIPMENT_BOOKING_NOT_ACTIVE");
        audit(user, "EQUIPMENT_RETURNED", id, store.householdOf(id), booking.equipmentId());
        return store.findBooking(id, null).orElseThrow();
    }

    /** household null = ADMIN; đơn của hộ khác trả 404 như đơn không tồn tại. */
    private Booking active(long id, Long household) {
        Booking booking = store.findBooking(id, household)
                .orElseThrow(() -> new NotFoundException("EQUIPMENT_BOOKING_NOT_FOUND"));
        if (!"BOOKED".equals(booking.status())) throw new ConflictException("EQUIPMENT_BOOKING_NOT_ACTIVE");
        return booking;
    }

    private Instant slot(String raw, Instant now) {
        Instant slot;
        try {
            slot = OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException ex) {
            throw new BadRequestException("VALIDATION");
        }
        if (!slot.isAfter(now) || slot.isAfter(now.plus(MAX_AHEAD))) throw new BadRequestException("VALIDATION");
        ZonedDateTime local = slot.atZone(ZONE);
        if (!local.truncatedTo(ChronoUnit.HOURS).equals(local)) throw new BadRequestException("VALIDATION");
        return slot;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static void requireFields(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject() || !allowed.containsAll(body.propertyNames())) {
            throw new BadRequestException("VALIDATION");
        }
    }

    private void audit(AuthenticatedUser user, String action, long bookingId, long household, long equipmentId) {
        audit.record(user.userId(), action, "EquipmentBooking", Long.toString(bookingId),
                Map.of("householdId", Long.toString(household), "equipmentId", Long.toString(equipmentId)));
    }
}
