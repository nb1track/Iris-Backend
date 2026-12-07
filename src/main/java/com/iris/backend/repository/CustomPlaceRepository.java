package com.iris.backend.repository;

import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface CustomPlaceRepository extends JpaRepository<CustomPlace, UUID> {

    /** Laufende Spots, an denen man ist (siehe GooglePlaceRepository). */
    default List<CustomPlace> findActivePlacesForUserLocation(double latitude, double longitude) {
        return findWithOwnerByIdIn(findActiveIdsForUserLocation(latitude, longitude));
    }

    @Query(value = """
        SELECT cp.id FROM custom_places cp
        WHERE (cp.is_live OR cp.scheduled_live_at <= NOW())
          AND cp.expires_at > NOW()
          AND ST_DWithin(cp.location, ST_MakePoint(:longitude, :latitude)::geography, 1050)
          AND ST_DWithin(cp.location, ST_MakePoint(:longitude, :latitude)::geography, cp.radius_meters + 50)
        """, nativeQuery = true)
    List<UUID> findActiveIdsForUserLocation(@Param("latitude") double latitude, @Param("longitude") double longitude);

    @EntityGraph(attributePaths = "owner")
    List<CustomPlace> findAllByOwnerOrderByCreatedAtDesc(User owner);

    /**
     * Höchstens 20 laufende Spots: zuerst die mit Trending Boost, dann die öffentlichen, an denen seit {@code since} die meisten
     * verschiedenen Leute ein sichtbares, nicht abgelaufenes Foto hochgeladen haben.
     */
    @Query("""
        SELECT cp FROM CustomPlace cp
        JOIN FETCH cp.owner
        LEFT JOIN (SELECT p.customPlace.id AS placeId, COUNT(DISTINCT p.uploader.id) AS uploaders, MAX(p.uploadedAt) AS newest
              FROM Photo p
              WHERE p.visibility IN ('PUBLIC', 'VISIBLE_TO_ALL') AND p.expiresAt > :now AND p.uploadedAt > :since
              GROUP BY p.customPlace.id) s ON s.placeId = cp.id
        WHERE (cp.isTrending = true OR (cp.accessType = 'PUBLIC' AND s.placeId IS NOT NULL))
          AND (cp.isLive = true OR cp.scheduledLiveAt <= :now)
          AND cp.expiresAt > :now
        ORDER BY cp.isTrending DESC, COALESCE(s.uploaders, 0) DESC, s.newest DESC NULLS LAST, cp.createdAt DESC
        LIMIT 20
        """)
    List<CustomPlace> findTrending(@Param("now") OffsetDateTime now, @Param("since") OffsetDateTime since);

    @EntityGraph(attributePaths = "owner")
    List<CustomPlace> findWithOwnerByIdIn(Collection<UUID> ids);

    /** Welcher dieser User steht gerade an welchem laufenden Spot? */
    @Query(value = """
        SELECT u.id AS userId, cp.id AS placeId FROM users u
        JOIN custom_places cp ON ST_DWithin(cp.location, u.last_location, 1050)
                             AND ST_DWithin(cp.location, u.last_location, cp.radius_meters + 50)
        WHERE u.id IN (:userIds)
          AND (cp.is_live OR cp.scheduled_live_at <= NOW())
          AND cp.expires_at > NOW()
        """, nativeQuery = true)
    List<UserAtSpot> findUsersAtSpots(@Param("userIds") List<UUID> userIds);

    interface UserAtSpot {
        UUID getUserId();
        UUID getPlaceId();
    }
}
