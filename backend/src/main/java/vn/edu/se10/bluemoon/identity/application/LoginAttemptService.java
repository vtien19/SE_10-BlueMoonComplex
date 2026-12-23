package vn.edu.se10.bluemoon.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.edu.se10.bluemoon.common.audit.AuditService;
import vn.edu.se10.bluemoon.identity.persistence.User;
import vn.edu.se10.bluemoon.identity.persistence.UserRepository;

@Service
public class LoginAttemptService {
    private static final String USERNAME_PATTERN = "[A-Za-z0-9._-]{3,100}";
    private static final String DUMMY_PASSWORD_HASH = new BCryptPasswordEncoder().encode("invalid-username-dummy-password");

    public record Result(AuthenticatedUser user, boolean authenticated) {}

    private final UserRepository users;
    private final AuthenticationManager authenticationManager;
    private final AuditService audit;
    private final Clock clock;
    private final LoginRateLimiter rateLimiter;
    private final PasswordEncoder passwordEncoder;

    public LoginAttemptService(UserRepository users, AuthenticationManager authenticationManager, AuditService audit, Clock clock) {
        this(users, authenticationManager, audit, clock, new LoginRateLimiter(clock, 10, Duration.ofMinutes(15)), new BCryptPasswordEncoder());
    }

    public LoginAttemptService(UserRepository users, AuthenticationManager authenticationManager, AuditService audit, Clock clock, LoginRateLimiter rateLimiter) {
        this(users, authenticationManager, audit, clock, rateLimiter, new BCryptPasswordEncoder());
    }

    @Autowired
    public LoginAttemptService(UserRepository users, AuthenticationManager authenticationManager, AuditService audit, Clock clock, LoginRateLimiter rateLimiter, PasswordEncoder passwordEncoder) {
        this.users = users; this.authenticationManager = authenticationManager; this.audit = audit; this.clock = clock; this.rateLimiter = rateLimiter; this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public Result login(String username, String password) {
        if (username == null || !username.matches(USERNAME_PATTERN)) {
            rateLimiter.reserve(null, username == null ? "" : username);
            passwordEncoder.matches(password == null ? "" : password, DUMMY_PASSWORD_HASH);
            return new Result(null, false);
        }
        User user = users.findByUsernameForUpdate(username).orElse(null);
        rateLimiter.reserve(user == null ? null : user.getId(), username);
        if (user == null) {
            // DaoAuthenticationProvider performs its dummy BCrypt match for unknown users.
            try { authenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(username, password)); }
            catch (AuthenticationException | IllegalArgumentException ignored) { }
            return new Result(null, false);
        }

        Instant now = clock.instant();
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            // So với hash giả để tài khoản đang khóa trả lời lâu như các nhánh khác, không lộ tên đăng nhập có tồn tại (NFR-SEC-05).
            passwordEncoder.matches(password, DUMMY_PASSWORD_HASH);
            return new Result(null, false);
        }
        if (!"ACTIVE".equals(user.getStatus()) || ("RESIDENT".equals(user.getRole().getCode()) && user.getHouseholdId() == null)) {
            dummyAuthenticate(username, password);
            return new Result(null, false);
        }

        Authentication authentication = null;
        try {
            authentication = authenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(user.getUsername(), password));
        } catch (AuthenticationException | IllegalArgumentException ignored) {
            // Failure is returned as data so lock counters and audit commit with this transaction.
        }
        if (authentication == null || !authentication.isAuthenticated()) {
            recordFailure(user, now);
            return new Result(null, false);
        }

        user.resetLoginFailures();
        rateLimiter.clear(user.getId());
        audit.record(user.getId(), "LOGIN_SUCCESS", "User", user.getId().toString(), null);
        return new Result(new AuthenticatedUser(user.getId(), user.getUsername(), user.getFullName(), user.getRole().getCode(), user.getHouseholdId(), user.isMustChangePassword(), user.getPasswordVersion()), true);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void recordFailure(User user, Instant now) {
        recordFailure(user, now, "LOGIN_FAILED");
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void recordFailure(User user, Instant now, String action) {
        if (!"ADMIN".equals(user.getRole().getCode())) {
            user.failedAttempt();
            if (user.getFailedLoginCount() >= LoginLockPolicy.failureThreshold(user.getLockLevel())) {
                int level = user.getLockLevel() == Integer.MAX_VALUE ? Integer.MAX_VALUE : user.getLockLevel() + 1;
                auditFailure(user, action);
                user.lock(LoginLockPolicy.lockedUntil(now, level));
                audit.record(user.getId(), "ACCOUNT_LOCKED", "User", user.getId().toString(),
                        Map.of("level", Integer.toString(level), "minutes", Long.toString(LoginLockPolicy.lockDuration(level).toMinutes())));
                return;
            }
        }
        auditFailure(user, action);
    }

    private void auditFailure(User user, String action) {
        audit.record(user.getId(), action, "User", user.getId().toString(),
                "PASSWORD_CHANGE_FAILED".equals(action) ? Map.of("failedCount", Integer.toString(user.getFailedLoginCount())) : null);
    }

    private void dummyAuthenticate(String username, String password) {
        try { authenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(username, password)); }
        catch (AuthenticationException | IllegalArgumentException ignored) { }
    }
}
