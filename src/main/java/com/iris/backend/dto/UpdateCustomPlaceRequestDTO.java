package com.iris.backend.dto;

import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.service.SpotPricing;
import jakarta.validation.constraints.*;

import java.time.OffsetDateTime;

// Alle Felder optional: null = nicht ändern
public record UpdateCustomPlaceRequestDTO(
        @Size(max = 100) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") String name,
        @Min(SpotPricing.MIN_RADIUS) @Max(SpotPricing.MAX_RADIUS) Integer radiusMeters,
        PlaceAccessType accessType,
        @Size(max = 72) String accessKey,
        Boolean isLive,
        OffsetDateTime scheduledLiveAt,
        @Future OffsetDateTime expiresAt,
        Boolean challengesActivated
) {}
