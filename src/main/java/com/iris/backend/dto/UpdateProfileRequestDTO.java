package com.iris.backend.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// Was fehlt, bleibt unverändert.
public record UpdateProfileRequestDTO(
        @Pattern(regexp = SignUpRequestDTO.USERNAME) String username,
        @Pattern(regexp = "(?s).*\\S.*") @Size(max = 100) String firstname,
        @Pattern(regexp = "(?s).*\\S.*") @Size(max = 100) String lastname
) {}
