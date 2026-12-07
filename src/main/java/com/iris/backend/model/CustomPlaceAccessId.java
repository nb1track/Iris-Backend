package com.iris.backend.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.io.Serializable;
import java.util.UUID;

@Embeddable
public record CustomPlaceAccessId(
        @Column(name = "custom_place_id") UUID customPlaceId,
        @Column(name = "user_id") UUID userId
) implements Serializable {}
