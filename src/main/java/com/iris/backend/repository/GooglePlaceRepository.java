package com.iris.backend.repository;

import com.iris.backend.model.GooglePlace;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

@Repository
public interface GooglePlaceRepository extends JpaRepository<GooglePlace, Long> {
    Optional<GooglePlace> findByGooglePlaceId(String googlePlaceId);

    @Query(value = """
    SELECT DISTINCT p.* FROM google_places p
    JOIN photos ph ON p.id = ph.google_place_id 
    WHERE (ph.visibility = 'PUBLIC' OR ph.visibility = 'VISIBLE_TO_ALL')
      AND ph.uploaded_at BETWEEN (CAST(:timestamp AS timestamptz) - interval '5 hours') AND CAST(:timestamp AS timestamptz)
      AND ST_DWithin(p.location, ST_MakePoint(:longitude, :latitude)::geography, :radiusInMeters)
    """, nativeQuery = true)
    List<GooglePlace> findPlacesWithActivePublicPhotosInTimeWindow(
            @Param("latitude") double latitude,
            @Param("longitude") double longitude,
            @Param("radiusInMeters") double radiusInMeters,
            @Param("timestamp") OffsetDateTime timestamp
    );

    @Query(value = """
        SELECT DISTINCT p.*
        FROM
            google_places p
        JOIN
            photos ph ON p.id = ph.google_place_id,
            jsonb_to_recordset(CAST(:historyJson AS jsonb)) AS h(latitude float, longitude float, "timestamp" timestamptz)
        WHERE
            ph.visibility = 'PUBLIC'
            AND ST_DWithin(p.location, ST_MakePoint(h.longitude, h.latitude)::geography, :radiusInMeters)
            AND ph.uploaded_at BETWEEN (h.timestamp - interval '5 hours') AND h.timestamp
        """, nativeQuery = true)
    List<GooglePlace> findPlacesMatchingHistoricalBatch(
            @Param("historyJson") String historyJson,
            @Param("radiusInMeters") double radiusInMeters
    );

    @Query(value = """
        SELECT * FROM google_places p
        WHERE ST_DWithin(p.location, ST_MakePoint(:longitude, :latitude)::geography, :radiusInMeters)
        """, nativeQuery = true)
    List<GooglePlace> findPlacesWithinRadius(
            @Param("latitude") double latitude,
            @Param("longitude") double longitude,
            @Param("radiusInMeters") double radiusInMeters
    );

    @Query(value = """
    SELECT * FROM google_places p
    WHERE ST_DWithin(
        p.location,
        ST_MakePoint(:longitude, :latitude)::geography,
        p.radius_meters
    )
    ORDER BY p.importance DESC
    """, nativeQuery = true)
    List<GooglePlace> findActivePlacesForUserLocation(
            @Param("latitude") double latitude,
            @Param("longitude") double longitude
    );

    /** Welcher dieser User steht gerade an welchem Ort? (1000 m = maximaler Radius, damit der Index greift) */
    @Query(value = """
        SELECT u.id AS userId, p.id AS placeId FROM users u
        JOIN google_places p ON ST_DWithin(p.location, u.last_location, 1000)
                            AND ST_DWithin(p.location, u.last_location, p.radius_meters)
        WHERE u.id IN (:userIds)
        """, nativeQuery = true)
    List<UserAtGooglePlace> findUsersAtPlaces(@Param("userIds") List<UUID> userIds);

    interface UserAtGooglePlace {
        UUID getUserId();
        Long getPlaceId();
    }
}
