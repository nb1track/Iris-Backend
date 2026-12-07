package com.iris.backend.model;

import jakarta.persistence.*;
import lombok.Getter;
import org.locationtech.jts.geom.Point;

import java.time.OffsetDateTime;

/** Wo und wann Google zuletzt nach Orten gefragt wurde. Geschrieben wird nur über GooglePlaceRepository. */
@Entity
@Table(name = "google_area_fetches")
@Getter
public class GoogleAreaFetch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, columnDefinition = "geography(Point, 4326)")
    private Point location;

    @Column(name = "fetched_at", nullable = false)
    private OffsetDateTime fetchedAt;
}
