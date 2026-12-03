package bus.authservice;

import java.time.OffsetDateTime;
import java.util.Optional;

import bus.authservice.dtos.requests.LoginRequest;
import bus.authservice.dtos.requests.RefreshRequest;
import bus.authservice.dtos.responses.AuthResponse;
import bus.authservice.exceptions.ForbiddenException;
import bus.authservice.exceptions.UnauthorizedException;
import bus.authservice.models.RefreshToken;
import bus.authservice.models.Role;
import bus.authservice.models.User;
import bus.authservice.repositories.RefreshTokenRepo;
import bus.authservice.repositories.UserRepo;
import bus.authservice.services.AuthService;
import bus.authservice.services.TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepo userRepo;
    @Mock
    private RefreshTokenRepo refreshTokenRepo;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private TokenService tokenService;

    @InjectMocks
    private AuthService authService;

    private User user;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(1L);
        user.setEmail("a@x.com");
        user.setFullName("Nguyen Van A");
        user.setPhoneNumber("0912345678");
        user.setPasswordHash("stored-hash");
        user.setRole(Role.CUSTOMER);
        user.setActive(true);
    }

    // Dặn TokenService trả token cho ca THÀNH CÔNG (chỉ gọi ở test cần)
    private OffsetDateTime stubIssueTokens() {
        OffsetDateTime refreshExpiry = OffsetDateTime.now().plusDays(7);
        when(tokenService.createAccessToken(user)).thenReturn("access-jwt");
        when(tokenService.issueRefreshToken(user))
                .thenReturn(new TokenService.IssuedRefreshToken("new-raw-refresh", refreshExpiry));
        when(tokenService.accessTtlSeconds()).thenReturn(900L);
        return refreshExpiry;
    }

    private RefreshToken storedToken(OffsetDateTime expiresAt, OffsetDateTime revokedAt) {
        RefreshToken token = new RefreshToken();
        token.setUser(user);
        token.setTokenHash("hash-of-raw");
        token.setExpiresAt(expiresAt);
        token.setRevokedAt(revokedAt);
        return token;
    }

    // ---------- login ----------

    @Test
    void login_returnsTokens_whenCredentialsValid() {
        when(userRepo.findByEmailIgnoreCase("a@x.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("password123", "stored-hash")).thenReturn(true);
        OffsetDateTime refreshExpiry = stubIssueTokens();

        // Email viết hoa + khoảng trắng: service phải chuẩn hóa trước khi tìm
        AuthResponse response = authService.login(new LoginRequest("  A@X.com ", "password123"));

        assertEquals("access-jwt", response.accessToken());
        assertEquals("new-raw-refresh", response.refreshToken());
        assertEquals("Bearer", response.tokenType());
        assertEquals(900L, response.accessExpiresInSeconds());
        assertEquals(refreshExpiry, response.refreshExpiresAt());
        assertEquals(1L, response.user().id());
    }

    @Test
    void login_throwsUnauthorized_whenEmailNotFound() {
        when(userRepo.findByEmailIgnoreCase("a@x.com")).thenReturn(Optional.empty());

        UnauthorizedException ex = assertThrows(UnauthorizedException.class,
                () -> authService.login(new LoginRequest("a@x.com", "password123")));

        assertEquals("Invalid email or password", ex.getMessage());
        verifyNoInteractions(passwordEncoder, tokenService);
    }

    @Test
    void login_throwsUnauthorized_withSameMessage_whenPasswordWrong() {
        when(userRepo.findByEmailIgnoreCase("a@x.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("wrong-password", "stored-hash")).thenReturn(false);

        UnauthorizedException ex = assertThrows(UnauthorizedException.class,
                () -> authService.login(new LoginRequest("a@x.com", "wrong-password")));

        // Cùng thông báo với "email không tồn tại" để không lộ email nào đã đăng ký
        assertEquals("Invalid email or password", ex.getMessage());
        verifyNoInteractions(tokenService);
    }

    @Test
    void login_throwsForbidden_whenAccountDisabled() {
        user.setActive(false);
        when(userRepo.findByEmailIgnoreCase("a@x.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("password123", "stored-hash")).thenReturn(true);

        assertThrows(ForbiddenException.class,
                () -> authService.login(new LoginRequest("a@x.com", "password123")));
        verifyNoInteractions(tokenService);
    }


    @Test
    void refresh_revokesOldTokenAndIssuesNewPair_whenValid() {
        RefreshToken stored = storedToken(OffsetDateTime.now().plusDays(1), null);
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.of(stored));
        stubIssueTokens();

        AuthResponse response = authService.refresh(new RefreshRequest("raw-refresh"));

        assertNotNull(stored.getRevokedAt());          // token cũ đã bị thu hồi (dùng một lần)
        assertEquals("access-jwt", response.accessToken());
        assertEquals("new-raw-refresh", response.refreshToken());
    }

    @Test
    void refresh_throwsUnauthorized_whenTokenUnknown() {
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.empty());

        UnauthorizedException ex = assertThrows(UnauthorizedException.class,
                () -> authService.refresh(new RefreshRequest("raw-refresh")));

        assertEquals("Invalid refresh token", ex.getMessage());
        verify(tokenService, never()).createAccessToken(any());
    }

    @Test
    void refresh_revokesAllTokensOfUser_whenTokenReused() {
        OffsetDateTime revokedBefore = OffsetDateTime.now().minusMinutes(5);
        RefreshToken stored = storedToken(OffsetDateTime.now().plusDays(1), revokedBefore);
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.of(stored));

        UnauthorizedException ex = assertThrows(UnauthorizedException.class,
                () -> authService.refresh(new RefreshRequest("raw-refresh")));

        assertEquals("Invalid refresh token", ex.getMessage());
        // Token cũ bị dùng lại: thu hồi toàn bộ phiên của người dùng này
        verify(refreshTokenRepo).revokeAllByUserId(eq(1L), any(OffsetDateTime.class));
        verify(tokenService, never()).issueRefreshToken(any());
    }

    @Test
    void refresh_throwsUnauthorized_whenTokenExpired() {
        RefreshToken stored = storedToken(OffsetDateTime.now().minusMinutes(1), null);
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.of(stored));

        UnauthorizedException ex = assertThrows(UnauthorizedException.class,
                () -> authService.refresh(new RefreshRequest("raw-refresh")));

        assertEquals("Refresh token has expired", ex.getMessage());
        verify(refreshTokenRepo, never()).revokeAllByUserId(any(), any());
    }

    @Test
    void refresh_throwsForbidden_whenAccountDisabled() {
        user.setActive(false);
        RefreshToken stored = storedToken(OffsetDateTime.now().plusDays(1), null);
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.of(stored));

        assertThrows(ForbiddenException.class,
                () -> authService.refresh(new RefreshRequest("raw-refresh")));
        verify(tokenService, never()).issueRefreshToken(any());
    }


    @Test
    void logout_revokesToken_whenValid() {
        RefreshToken stored = storedToken(OffsetDateTime.now().plusDays(1), null);
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.of(stored));

        authService.logout(new RefreshRequest("raw-refresh"));

        assertNotNull(stored.getRevokedAt());
    }

    @Test
    void logout_doesNothing_whenTokenUnknown() {
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> authService.logout(new RefreshRequest("raw-refresh")));
    }

    @Test
    void logout_keepsOriginalRevokedTime_whenAlreadyRevoked() {
        OffsetDateTime revokedBefore = OffsetDateTime.now().minusHours(1);
        RefreshToken stored = storedToken(OffsetDateTime.now().plusDays(1), revokedBefore);
        when(tokenService.hash("raw-refresh")).thenReturn("hash-of-raw");
        when(refreshTokenRepo.findByTokenHash("hash-of-raw")).thenReturn(Optional.of(stored));

        authService.logout(new RefreshRequest("raw-refresh"));

        assertEquals(revokedBefore, stored.getRevokedAt());
    }
}