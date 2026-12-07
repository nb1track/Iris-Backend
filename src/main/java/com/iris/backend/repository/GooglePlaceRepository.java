package com.iris.backend.repository;

import com.iris.backend.model.GooglePlace;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * "Am Ort" heisst überall: der Kreis des Orts und der Kreis um den User (50 m, SpotAccessService.USER_RADIUS_METERS)
 * überschneiden sich. Die fixen 1050 m (maximaler Radius + 50) sind nur da, damit der räumliche Index greift.
 */
@Repository
public interface GooglePlaceRepository extends JpaRepository<GooglePlace, Long> {

    @Query(value = """
        SELECT * FROM google_places p
        WHERE ST_DWithin(p.location, ST_MakePoint(:longitude, :latitude)::geography, 1050)
          AND ST_DWithin(p.location, ST_MakePoint(:longitude, :latitude)::geography, COALESCE(p.radius_meters, 100) + 50)
        """, nativeQuery = true)
    List<GooglePlace> findActivePlacesForUserLocation(@Param("latitude") double latitude, @Param("longitude") double longitude);

    /** Welcher dieser User steht gerade an welchem Ort? */
    @Query(value = """
        SELECT u.id AS userId, p.id AS placeId FROM users u
        JOIN google_places p ON ST_DWithin(p.location, u.last_location, 1050)
                            AND ST_DWithin(p.location, u.last_location, COALESCE(p.radius_meters, 100) + 50)
        WHERE u.id IN (:userIds)
        """, nativeQuery = true)
    List<UserAtGooglePlace> findUsersAtPlaces(@Param("userIds") List<UUID> userIds);

    interface UserAtGooglePlace {
        UUID getUserId();
        Long getPlaceId();
    }

    // --- Abgleich mit Google ---

    /** Wurde Google in dieser Gegend in den letzten 30 Tagen gefragt? */
    @Query(value = """
        SELECT EXISTS (SELECT 1 FROM google_area_fetches f
                       WHERE f.fetched_at > NOW() - interval '30 days'
                         AND ST_DWithin(f.location, ST_MakePoint(:longitude, :latitude)::geography, 25))
        """, nativeQuery = true)
    boolean wasFetchedRecently(@Param("latitude") double latitude, @Param("longitude") double longitude);

    @Modifying
    @Query(value = "INSERT INTO google_area_fetches (location, fetched_at) VALUES (ST_MakePoint(:longitude, :latitude)::geography, NOW())", nativeQuery = true)
    void markFetched(@Param("latitude") double latitude, @Param("longitude") double longitude);

    /** Neue Orte anlegen, bekannte aktualisieren, alles in einer Abfrage. */
    @Modifying
    @Query(value = """
        INSERT INTO google_places (google_place_id, name, address, location, radius_meters, importance, created_at)
        SELECT DISTINCT ON (x.id) x.id, LEFT(x.name, 255), LEFT(x.address, 255),
               ST_MakePoint(x.longitude, x.latitude)::geography, x.radius, x.importance, NOW()
        FROM jsonb_to_recordset(CAST(:placesJson AS jsonb))
             AS x(id text, name text, address text, latitude float, longitude float, radius int, importance int)
        ON CONFLICT (google_place_id) DO UPDATE
        SET name = EXCLUDED.name, address = EXCLUDED.address, location = EXCLUDED.location,
            radius_meters = EXCLUDED.radius_meters, importance = EXCLUDED.importance
        """, nativeQuery = true)
    void upsertAll(@Param("placesJson") String placesJson);
}
