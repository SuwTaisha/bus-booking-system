package bus.authservice;

import java.util.Optional;

import bus.authservice.dtos.requests.RegisterRequest;
import bus.authservice.dtos.responses.UserResponse;
import bus.authservice.exceptions.ConflictException;
import bus.authservice.exceptions.ForbiddenException;
import bus.authservice.exceptions.ResourceNotFoundException;
import bus.authservice.models.Role;
import bus.authservice.models.User;
import bus.authservice.repositories.UserRepo;
import bus.authservice.services.UserService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserRepo userRepo;
    @Mock
    private PasswordEncoder passwordEncoder;

    @InjectMocks
    private UserService userService;

    private RegisterRequest request() {
        return new RegisterRequest("a@x.com", "password123", "Nguyen Van A", "0912345678");
    }


    @Test
    void register_throwsConflict_whenEmailTaken() {
        when(userRepo.existsByEmailIgnoreCase("a@x.com")).thenReturn(true);
        when(userRepo.existsByPhoneNumber("0912345678")).thenReturn(false);

        ConflictException ex = assertThrows(ConflictException.class, () -> userService.register(request()));

        assertEquals("Email is already taken", ex.getMessage());
        verify(userRepo, never()).save(any());
    }

    @Test
    void register_throwsConflict_whenPhoneTaken() {
        when(userRepo.existsByEmailIgnoreCase("a@x.com")).thenReturn(false);
        when(userRepo.existsByPhoneNumber("0912345678")).thenReturn(true);

        ConflictException ex = assertThrows(ConflictException.class, () -> userService.register(request()));

        assertEquals("Phone number is already taken", ex.getMessage());
        verify(userRepo, never()).save(any());
    }

    @Test
    void register_throwsConflict_whenBothTaken() {
        when(userRepo.existsByEmailIgnoreCase("a@x.com")).thenReturn(true);
        when(userRepo.existsByPhoneNumber("0912345678")).thenReturn(true);

        ConflictException ex = assertThrows(ConflictException.class, () -> userService.register(request()));

        assertEquals("Email and phone number are already taken", ex.getMessage());
        verify(userRepo, never()).save(any());
    }

    @Test
    void register_savesNormalizedCustomerWithHashedPassword() {
        RegisterRequest dirty = new RegisterRequest("  A@X.com ", "password123", " Nguyen Van A ", "+84912345678");

        when(userRepo.existsByEmailIgnoreCase("a@x.com")).thenReturn(false);
        when(userRepo.existsByPhoneNumber("0912345678")).thenReturn(false);
        when(passwordEncoder.encode("password123")).thenReturn("hashed-password");
        when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        UserResponse response = userService.register(dirty);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepo).save(captor.capture());
        User saved = captor.getValue();

        assertEquals("a@x.com", saved.getEmail());
        assertEquals("0912345678", saved.getPhoneNumber());
        assertEquals("Nguyen Van A", saved.getFullName());
        assertEquals("hashed-password", saved.getPasswordHash());
        assertNotEquals("password123", saved.getPasswordHash());
        assertEquals(Role.CUSTOMER, saved.getRole());
        assertTrue(saved.isActive());

        assertEquals("a@x.com", response.email());
        assertEquals(Role.CUSTOMER, response.role());
    }


    @Test
    void getById_returnsUser_whenActive() {
        User user = new User();
        user.setId(1L);
        user.setEmail("a@x.com");
        user.setActive(true);
        when(userRepo.findById(1L)).thenReturn(Optional.of(user));

        UserResponse response = userService.getById(1L);

        assertEquals(1L, response.id());
    }

    @Test
    void getById_throwsNotFound_whenMissing() {
        when(userRepo.findById(99L)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> userService.getById(99L));
    }

    @Test
    void getById_throwsForbidden_whenAccountDisabled() {
        User user = new User();
        user.setId(1L);
        user.setActive(false);
        when(userRepo.findById(1L)).thenReturn(Optional.of(user));

        assertThrows(ForbiddenException.class, () -> userService.getById(1L));
    }
}