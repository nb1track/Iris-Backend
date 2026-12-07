package com.iris.backend.model;

import jakarta.persistence.*;
import lombok.Getter;

import java.time.OffsetDateTime;

/** blocker hat blocked blockiert. Geschrieben wird nur über UserBlockRepository. */
@Entity
@Table(name = "user_blocks")
@Getter
public class UserBlock {

    @EmbeddedId
    private UserBlockId id;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;
}
