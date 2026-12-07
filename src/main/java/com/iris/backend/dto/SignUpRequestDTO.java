package com.iris.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// Die Telefonnummer kommt aus dem Firebase-Token, dort ist sie per SMS bestätigt.
public record SignUpRequestDTO(
        @NotNull @Pattern(regexp = USERNAME) String username,
        @NotBlank @Size(max = 100) String firstname,
        @NotBlank @Size(max = 100) String lastname,
        @Size(max = 20_000_000) String base64Image // optional
) {
    /** 3 bis 30 Buchstaben, Zahlen, Punkte und Unterstriche. */
    public static final String USERNAME = "[\\p{L}\\p{N}._]{3,30}";
}
