package com.iris.backend.model;

import com.iris.backend.model.enums.SpotAccessStatus;
import jakarta.persistence.*;
import lombok.Getter;

import java.time.OffsetDateTime;

/** Zugang eines Users zu einem geschützten Spot. Geschrieben wird nur über CustomPlaceAccessRepository. */
@Entity
@Table(name = "custom_place_access")
@Getter
public class CustomPlaceAccess {

    @EmbeddedId
    private CustomPlaceAccessId id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SpotAccessStatus status;

    // Passwort-Versuche seit attemptsSince
    @Column(nullable = false)
    private int attempts;

    @Column(name = "attempts_since", nullable = false)
    private OffsetDateTime attemptsSince;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;
}
