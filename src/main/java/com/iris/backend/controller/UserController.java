package com.iris.backend.controller;

import com.iris.backend.dto.*;
import com.iris.backend.model.User;
import com.iris.backend.service.AccountDeletionService;
import com.iris.backend.service.FirebaseAuthService;
import com.iris.backend.service.RateLimiter;
import com.iris.backend.service.UserService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private static final int CHECKS_PER_MINUTE_AND_IP = 20;

    private final UserService userService;
    private final AccountDeletionService accountDeletionService;
    private final FirebaseAuthService firebaseAuthService;
    private final RateLimiter rateLimiter;

    public UserController(UserService userService, AccountDeletionService accountDeletionService,
                          FirebaseAuthService firebaseAuthService, RateLimiter rateLimiter) {
        this.userService = userService;
        this.accountDeletionService = accountDeletionService;
        this.firebaseAuthService = firebaseAuthService;
        this.rateLimiter = rateLimiter;
    }

    // --- Ohne Login ---

    /** Ist diese Telefonnummer nicht gesperrt? */
    @PostMapping("/checkAllowed")
    public boolean checkAllowed(@RequestBody CheckAllowedRequestDTO request,
                                @RequestHeader(name = "X-Forwarded-For", defaultValue = "") String forwardedFor) {
        // Den letzten Eintrag setzt Cloud Run selbst, die davor kann der Aufrufer fälschen
        String ip = forwardedFor.substring(forwardedFor.lastIndexOf(',') + 1).strip();
        rateLimiter.check("checkAllowed:" + ip, CHECKS_PER_MINUTE_AND_IP);
        return userService.checkAllowed(request.phoneNumber());
    }

    /** Das Firebase-Token muss eine bestätigte Telefonnummer enthalten. */
    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public UserDTO signUp(@RequestHeader(name = "Authorization", required = false) String authHeader,
                          @RequestBody @Valid SignUpRequestDTO request) {
        return userService.register(firebaseAuthService.verify(authHeader), request);
    }

    // --- Eigenes Konto ---

    @GetMapping("/me")
    public MyProfileDTO getMyProfile(@AuthenticationPrincipal User user) {
        return userService.getMyProfile(user);
    }

    /** Ändert Benutzername, Vor- und Nachname; was fehlt, bleibt. */
    @PatchMapping("/me")
    public MyProfileDTO updateProfile(@AuthenticationPrincipal User user, @RequestBody @Valid UpdateProfileRequestDTO request) {
        return userService.updateProfile(user, request);
    }

    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAccount(@AuthenticationPrincipal User user) {
        accountDeletionService.delete(user);
    }

    @GetMapping("/me/export")
    public UserDataExportDTO exportUserData(@AuthenticationPrincipal User user) {
        return userService.exportUserData(user);
    }

    @PostMapping(value = "/me/profile-image", consumes = "multipart/form-data")
    public UserDTO updateProfileImage(@AuthenticationPrincipal User user, @RequestPart("file") MultipartFile file) throws IOException {
        return userService.updateProfileImage(user, file.getBytes());
    }

    @PutMapping("/me/location")
    public void updateLocation(@AuthenticationPrincipal User user, @RequestBody @Valid LocationUpdateRequestDTO request) {
        userService.updateUserLocation(user, request);
    }

    @PutMapping("/me/fcm-token")
    public void updateFcmToken(@AuthenticationPrincipal User user, @RequestBody @Valid FcmTokenUpdateRequestDTO request) {
        userService.updateFcmToken(user, request.token());
    }

    // --- Andere ---

    /** Fremde in der Nähe des zuletzt gemeldeten Standorts (PUT /me/location). */
    @GetMapping("/nearby")
    public List<UserDTO> getNearbyUsers(@AuthenticationPrincipal User user) {
        return userService.getNearbyUsers(user);
    }
}
