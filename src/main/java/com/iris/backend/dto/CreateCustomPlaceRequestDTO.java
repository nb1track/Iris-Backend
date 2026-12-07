package com.iris.backend.dto;

import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.service.SpotPricing;
import jakarta.validation.constraints.*;

import java.time.OffsetDateTime;

public record CreateCustomPlaceRequestDTO(
        @NotBlank @Size(max = 100) String name,
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
        @NotNull @Min(SpotPricing.MIN_RADIUS) @Max(SpotPricing.MAX_RADIUS) Integer radiusMeters,
        @NotNull PlaceAccessType accessType,
        @Size(max = 72) String accessKey, // Optional, für Passwort/QR
        Boolean isTrending, // Trending Boost (kostenpflichtig), null = nein
        @NotNull Boolean isLive,
        OffsetDateTime scheduledLiveAt, // Optional
        @NotNull @Min(1) @Max(SpotPricing.MAX_DAYS) Integer durationDays, // ab Start des Spots
        Boolean challengesActivated
) {}
