package com.iris.backend.controller;

import com.iris.backend.dto.UserDTO;
import com.iris.backend.model.User;
import com.iris.backend.service.UserService;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.data.domain.Page;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/search")
public class SearchController {

    private final UserService userService;

    public SearchController(UserService userService) {
        this.userService = userService;
    }

    /** Sucht im Benutzernamen; höchstens 50 pro Seite. */
    @GetMapping("/users")
    public Page<UserDTO> searchUsers(@AuthenticationPrincipal User user,
                                     @RequestParam @NotBlank String query,
                                     @RequestParam(defaultValue = "0") @Min(0) int page,
                                     @RequestParam(defaultValue = "20") @Min(1) int size) {
        return userService.searchUsers(query, user, page, size);
    }
}
