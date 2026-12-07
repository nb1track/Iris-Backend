package com.iris.backend.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record UserDataExportDTO(
        UUID userId,
        String username,
        String firstname,
        String lastname,
        String email,
        String phoneNumber,
        OffsetDateTime createdAt,
        Double lastLatitude,
        Double lastLongitude,
        OffsetDateTime lastLocationUpdatedAt,
        List<ExportedPhotoDTO> uploadedPhotos, // storageUrl ist 60 Minuten gültig
        List<ExportedFriendshipDTO> friends
) {}
