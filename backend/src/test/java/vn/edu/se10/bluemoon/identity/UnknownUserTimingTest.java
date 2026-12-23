package vn.edu.se10.bluemoon.identity;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import vn.edu.se10.bluemoon.common.audit.AuditService;
import vn.edu.se10.bluemoon.identity.application.AccountUserDetailsService;
import vn.edu.se10.bluemoon.identity.application.LoginAttemptService;
import vn.edu.se10.bluemoon.identity.application.LoginRateLimiter;
import vn.edu.se10.bluemoon.identity.persistence.Role;
import vn.edu.se10.bluemoon.identity.persistence.User;
import vn.edu.se10.bluemoon.identity.persistence.UserRepository;

class UnknownUserTimingTest {
    @Test void unknownUserStillPerformsDummyBcryptMatchWithoutAudit() {
        var users = mock(UserRepository.class);
        when(users.findByUsernameForUpdate(anyString())).thenReturn(Optional.empty());
        when(users.findByUsername(anyString())).thenReturn(Optional.empty());
        var encoder = spy(new BCryptPasswordEncoder());
        var provider = new DaoAuthenticationProvider(new AccountUserDetailsService(users));
        provider.setPasswordEncoder(encoder);
        var audit = mock(AuditService.class);
        var service = new LoginAttemptService(users, new ProviderManager(provider), audit, Clock.systemUTC());
        org.assertj.core.api.Assertions.assertThat(service.login("missing", "wrong").authenticated()).isFalse();
        verify(encoder).matches(eq("wrong"), anyString());
        verifyNoInteractions(audit);
    }

    @Test void lockedUserStillPerformsDummyBcryptMatchWithoutAudit() {
        var now = Instant.parse("2026-11-07T00:00:00Z");
        var clock = Clock.fixed(now, ZoneOffset.UTC);
        var user = User.create("resident", "Resident", null, "real-hash", mock(Role.class), null, false, now);
        user.lock(now.plusSeconds(60));
        var users = mock(UserRepository.class);
        when(users.findByUsernameForUpdate("resident")).thenReturn(Optional.of(user));
        var encoder = spy(new BCryptPasswordEncoder());
        var manager = mock(AuthenticationManager.class);
        var audit = mock(AuditService.class);
        var service = new LoginAttemptService(users, manager, audit, clock, new LoginRateLimiter(clock, 10, Duration.ofMinutes(15)), encoder);
        org.assertj.core.api.Assertions.assertThat(service.login("resident", "wrong").authenticated()).isFalse();
        verify(encoder).matches(eq("wrong"), anyString());
        verify(encoder, never()).matches(any(), eq("real-hash"));
        verifyNoInteractions(manager, audit);
    }
}
