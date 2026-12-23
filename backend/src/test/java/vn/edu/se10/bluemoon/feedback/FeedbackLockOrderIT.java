package vn.edu.se10.bluemoon.feedback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.edu.se10.bluemoon.equipment.persistence.EquipmentStore;
import vn.edu.se10.bluemoon.feedback.persistence.FeedbackStore;
import vn.edu.se10.bluemoon.identity.application.AuthenticatedUser;
import vn.edu.se10.bluemoon.visitor.persistence.VisitorStore;

/**
 * Một cư dân gửi phản ánh cùng lúc với thao tác khác của chính mình. Cả hai giao dịch cần khóa households và users;
 * nếu khóa ngược thứ tự nhau thì MySQL phát hiện deadlock, hủy một giao dịch và người dùng nhận 500.
 */
@SpringBootTest(properties = "app.reminder.enabled=false")
@AutoConfigureMockMvc
class FeedbackLockOrderIT {
    private static final long HOLD_MILLIS = 1500;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean FeedbackStore feedbackStore;
    @MockitoSpyBean VisitorStore visitorStore;
    @MockitoSpyBean EquipmentStore equipmentStore;

    private final OffsetDateTime tomorrow = OffsetDateTime.now(ZoneOffset.ofHours(7)).plusDays(1).truncatedTo(ChronoUnit.HOURS);
    private final CyclicBarrier bothHoldFirstLock = new CyclicBarrier(2);
    private String marker;
    private long household;
    private long resident;
    private long equipment;

    @BeforeEach
    void setup() throws Throwable {
        marker = "lock" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        jdbc.update("INSERT INTO households(household_code,apartment_code,area_m2,status,created_at,updated_at) VALUES(?,?,50,'ACTIVE',NOW(6),NOW(6))", marker, marker);
        household = jdbc.queryForObject("SELECT id FROM households WHERE household_code=?", Long.class, marker);
        jdbc.update("INSERT INTO users(role_id,username,password_hash,full_name,status,household_id,created_at,updated_at) VALUES((SELECT id FROM roles WHERE code='RESIDENT'),?,'unused','test','ACTIVE',?,NOW(6),NOW(6))", marker, household);
        resident = jdbc.queryForObject("SELECT id FROM users WHERE username=?", Long.class, marker);
        jdbc.update("INSERT INTO equipment(name) VALUES(?)", marker);
        equipment = jdbc.queryForObject("SELECT id FROM equipment WHERE name=?", Long.class, marker);
        doAnswer(keepLockUntilOtherSideHasOne()).when(feedbackStore).lockUser(resident);
    }

    @AfterEach
    void cleanup() {
        reset(feedbackStore, visitorStore, equipmentStore);
        jdbc.update("DELETE FROM visitors WHERE household_id=?", household);
        jdbc.update("DELETE FROM equipment_bookings WHERE household_id=?", household);
        jdbc.update("DELETE FROM equipment WHERE name=?", marker);
        jdbc.update("DELETE FROM feedback WHERE created_by=?", resident);
        jdbc.update("DELETE FROM audit_log WHERE actor_user_id=?", resident);
        jdbc.update("DELETE FROM users WHERE id=?", resident);
        jdbc.update("DELETE FROM households WHERE id=?", household);
    }

    @Test
    void feedbackAndVisitorRegistrationBothSucceed() throws Exception {
        doAnswer(keepLockUntilOtherSideHasOne()).when(visitorStore).lockHousehold(household);

        assertBothCreated(json("/api/v1/resident/visitors", "{\"visitorName\":\"Khach\",\"visitAt\":\"" + tomorrow + "\"}"));

        assertEquals(1, rows("feedback"));
        assertEquals(1, rows("visitors"));
    }

    @Test
    void feedbackAndEquipmentBookingBothSucceed() throws Exception {
        doAnswer(keepLockUntilOtherSideHasOne()).when(equipmentStore).lockHousehold(household);

        assertBothCreated(json("/api/v1/resident/equipment-bookings", "{\"equipmentId\":" + equipment + ",\"slotStart\":\"" + tomorrow + "\"}"));

        assertEquals(1, rows("feedback"));
        assertEquals(1, rows("equipment_bookings"));
    }

    /**
     * Lấy khóa thật rồi giữ cho tới khi luồng kia cũng giữ khóa đầu tiên của nó, để tình huống xấu nhất luôn xảy ra.
     * Khi hai luồng khóa cùng thứ tự, luồng kia đang phải chờ khóa này nên không tới được: hết giờ thì đi tiếp.
     */
    private Answer<Object> keepLockUntilOtherSideHasOne() {
        return call -> {
            Object result = call.callRealMethod();
            try {
                bothHoldFirstLock.await(HOLD_MILLIS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | BrokenBarrierException otherSideIsWaitingForThisLock) {
                // Đúng thứ tự khóa: không có vòng chờ.
            }
            return result;
        };
    }

    private void assertBothCreated(RequestBuilder otherAction) throws Exception {
        var feedback = multipart("/api/v1/resident/feedback").param("description", "Den hanh lang hong").with(resident()).with(csrf().asHeader());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> mvc.perform(feedback).andReturn().getResponse().getStatus());
            var second = pool.submit(() -> mvc.perform(otherAction).andReturn().getResponse().getStatus());
            assertEquals(List.of(201, 201), List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)));
        }
    }

    private RequestBuilder json(String path, String body) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content(body).with(resident()).with(csrf());
    }

    private RequestPostProcessor resident() {
        var principal = new AuthenticatedUser(resident, "test", "test", "RESIDENT", household, false);
        return authentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of(new SimpleGrantedAuthority("ROLE_RESIDENT"))));
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE household_id=?", Integer.class, household);
    }
}
