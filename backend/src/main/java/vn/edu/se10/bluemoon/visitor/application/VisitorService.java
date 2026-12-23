package vn.edu.se10.bluemoon.visitor.application;

import tools.jackson.databind.JsonNode;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.edu.se10.bluemoon.billing.api.PageResponse;
import vn.edu.se10.bluemoon.common.audit.AuditService;
import vn.edu.se10.bluemoon.common.error.*;
import vn.edu.se10.bluemoon.identity.application.AuthenticatedUser;
import vn.edu.se10.bluemoon.residency.application.VehiclePlate;
import vn.edu.se10.bluemoon.visitor.api.VisitorController.VisitorResponse;
import vn.edu.se10.bluemoon.visitor.persistence.VisitorStore;

@Service
public class VisitorService {
    private static final ZoneId ZONE=ZoneId.of("Asia/Ho_Chi_Minh");
    private final VisitorStore store;
    private final AuditService audit;
    private final Clock clock;
    public VisitorService(VisitorStore store,AuditService audit,Clock clock) { this.store=store; this.audit=audit; this.clock=clock; }
    public long household(AuthenticatedUser user) {
        if (!"RESIDENT".equals(user.role())) throw new ForbiddenException("FORBIDDEN");
        if (user.householdId()==null) throw new ForbiddenException("HOUSEHOLD_REQUIRED");
        return user.householdId();
    }
    private boolean allowed(JsonNode body) { for (String field : body.propertyNames()) if (!Set.of("visitorName","visitAt","plate").contains(field)) return false; return true; }
    private void admin(AuthenticatedUser user) { if (!"ADMIN".equals(user.role())) throw new ForbiddenException("FORBIDDEN"); }
    @Transactional
    public VisitorResponse register(AuthenticatedUser user,JsonNode body) {
        long household=household(user);
        if (body==null || !body.isObject() || !allowed(body)) throw new BadRequestException("VALIDATION");
        JsonNode nameNode=body.get("visitorName"), visitNode=body.get("visitAt"), plateNode=body.get("plate");
        if (nameNode==null || !nameNode.isTextual() || visitNode==null || !visitNode.isTextual() || (plateNode!=null && !plateNode.isNull() && !plateNode.isTextual())) throw new BadRequestException("VALIDATION");
        String name=nameNode.asString().strip();
        if (name.isEmpty() || name.codePointCount(0,name.length())>100) throw new BadRequestException("VALIDATION");
        Instant visit;
        try { visit=OffsetDateTime.parse(visitNode.asString()).toInstant(); } catch (DateTimeParseException ex) { throw new BadRequestException("VALIDATION"); }
        Instant now=clock.instant();
        if (visit.isBefore(now.atZone(ZONE).toLocalDate().atStartOfDay(ZONE).toInstant()) || visit.isAfter(now.plus(Duration.ofDays(30)))) throw new BadRequestException("VALIDATION");
        visit=visit.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String plate=plateNode==null || plateNode.isNull()?null:VehiclePlate.normalize(plateNode.asString());
        // REPEATABLE READ: countDay phải là phép đọc nhất quán đầu tiên sau khóa hộ; SELECT thường trước khóa tạo snapshot cũ.
        // Thứ tự khóa chung với FeedbackService: households rồi users (S qua FK).
        if (!"ACTIVE".equals(store.lockHousehold(household))) throw new ConflictException("HOUSEHOLD_INACTIVE");
        LocalDate day=visit.atZone(ZONE).toLocalDate();
        if (store.countDay(household,day.atStartOfDay(ZONE).toInstant(),day.plusDays(1).atStartOfDay(ZONE).toInstant())>=10) throw new ConflictException("VISITOR_LIMIT_EXCEEDED");
        long id=store.insert(household,user.userId(),name,visit,plate,now.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        audit.record(user.userId(),"VISITOR_REGISTERED","Visitor",Long.toString(id),Map.of("householdId",Long.toString(household)));
        return store.find(id);
    }
    @Transactional(readOnly=true)
    public PageResponse<VisitorResponse> list(AuthenticatedUser user,boolean resident,int page,int size) {
        Long household;
        if (resident) household=household(user); else { admin(user); household=null; }
        if (page<0 || size<1 || size>100) throw new BadRequestException("INVALID_FILTER");
        Instant cutoff=clock.instant().minus(Duration.ofDays(30)).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        long count=store.count(household,cutoff);
        return new PageResponse<>(store.list(household,cutoff,page,size),page,size,count,(int)((count+size-1)/size));
    }
    @Transactional
    public int purge(AuthenticatedUser user) {
        admin(user);
        int deleted=store.purge(clock.instant().minus(Duration.ofDays(30)).truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        audit.record(user.userId(),"VISITOR_PURGED","Visitor",null,Map.of("deleted",Integer.toString(deleted)));
        return deleted;
    }
}
