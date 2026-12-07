package com.iris.backend.dto;

import com.iris.backend.model.enums.PhotoVisibility;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record PhotoUploadRequestDTO(
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
        @NotNull PhotoVisibility visibility,
        Long googlePlaceId, // höchstens eine der beiden IDs
        UUID customPlaceId,
        List<@NotNull UUID> friendIds, // leer = alle Freunde; gilt nicht bei "nur am Ort"
        UUID challengeId
) {}
