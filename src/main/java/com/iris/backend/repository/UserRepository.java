package com.iris.backend.repository;

import com.iris.backend.model.User;
import org.locationtech.jts.geom.Point;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByFirebaseUid(String firebaseUid);

    @Query("SELECT COUNT(u) > 0 FROM User u WHERE LOWER(u.username) = LOWER(:username)")
    boolean isUsernameTaken(@Param("username") String username);

    /**
     * Findet alle Benutzer aus einer gegebenen Liste von IDs (Freunden),
     * die sich innerhalb eines bestimmten Radius um einen gegebenen Punkt befinden.
     * Diese Methode wird für die "Freunde in der Nähe"-Funktion an einem Ort verwendet.
     */
    @Query(value = """
        SELECT * FROM users u
        WHERE u.id IN :friendIds
        AND u.last_location IS NOT NULL
        AND ST_DWithin(u.last_location, :location, :radius, false)
        """, nativeQuery = true)
    List<User> findFriendsByIdsAndLocation(
            @Param("friendIds") List<UUID> friendIds,
            @Param("location") Point location,
            @Param("radius") double radius
    );

    /**
     * Finds all users within a given radius of a location, excluding a specific user.
     * This uses a native query for spatial search and replaces the old, problematic method.
     */
    /**
     * Fremde in der Nähe, nächste zuerst: wer gerade am selben Ort ist wie man selbst (je nach Ort also näher oder weiter weg),
     * sonst wer höchstens 100 m entfernt ist (zwei Kreise à 50 m). 2100 m = zwei User am Rand des grössten Orts, für den Index.
     */
    @Query(value = """
        WITH me AS MATERIALIZED (
            SELECT last_location AS loc FROM users
            WHERE id = :userId AND last_location_updated_at > NOW() - interval '5 minutes'
        ),
        here AS MATERIALIZED (
            SELECT p.location AS loc, COALESCE(p.radius_meters, 100) + 50 AS radius
            FROM google_places p JOIN me ON ST_DWithin(p.location, me.loc, 1050)
                                        AND ST_DWithin(p.location, me.loc, COALESCE(p.radius_meters, 100) + 50)
            UNION ALL
            SELECT cp.location, cp.radius_meters + 50
            FROM custom_places cp JOIN me ON ST_DWithin(cp.location, me.loc, 1050)
                                         AND ST_DWithin(cp.location, me.loc, cp.radius_meters + 50)
            WHERE (cp.is_live OR cp.scheduled_live_at <= NOW()) AND cp.expires_at > NOW()
        )
        SELECT u.* FROM users u JOIN me ON ST_DWithin(u.last_location, me.loc, 2100)
        WHERE u.id <> :userId
          AND u.location_sharing
          AND u.last_location_updated_at > NOW() - interval '5 minutes'
          AND (ST_DWithin(u.last_location, me.loc, 100)
            OR EXISTS (SELECT 1 FROM here WHERE ST_DWithin(u.last_location, here.loc, here.radius)))
          AND NOT EXISTS (SELECT 1 FROM user_blocks b
                          WHERE (b.blocker_id = u.id AND b.blocked_id = :userId)
                             OR (b.blocked_id = u.id AND b.blocker_id = :userId))
          AND NOT EXISTS (SELECT 1 FROM friendships f
                          WHERE (f.user_one_id = u.id AND f.user_two_id = :userId)
                             OR (f.user_two_id = u.id AND f.user_one_id = :userId))
        ORDER BY ST_Distance(u.last_location, me.loc)
        LIMIT 100
        """, nativeQuery = true)
    List<User> findStrangersNearby(@Param("userId") UUID userId);

    /** query: Platzhalter mit ! maskiert. Wer so anfängt zuerst, kürzeste Namen zuerst. */
    @Query("""
        SELECT u FROM User u
        WHERE LOWER(u.username) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '!'
          AND u.id <> :currentUserId
          AND NOT EXISTS (SELECT 1 FROM UserBlock b
                          WHERE (b.id.blockerId = u.id AND b.id.blockedId = :currentUserId)
                             OR (b.id.blockedId = u.id AND b.id.blockerId = :currentUserId))
        ORDER BY CASE WHEN LOWER(u.username) LIKE LOWER(CONCAT(:query, '%')) ESCAPE '!' THEN 0 ELSE 1 END,
                 LENGTH(u.username), u.username
        """)
    Page<User> searchUsers(@Param("query") String query, @Param("currentUserId") UUID currentUserId, Pageable pageable);

    // Gezielte Updates statt save(user): sonst überschreiben sich gleichzeitige Requests gegenseitig
    @Modifying
    @Query("UPDATE User u SET u.lastLocation = :location, u.lastLocationUpdatedAt = :now WHERE u.id = :userId")
    void setLocation(@Param("userId") UUID userId, @Param("location") Point location, @Param("now") OffsetDateTime now);

    @Modifying
    @Query("UPDATE User u SET u.fcmToken = :token WHERE u.id = :userId")
    void setFcmToken(@Param("userId") UUID userId, @Param("token") String token);

    @Modifying
    @Query("UPDATE User u SET u.fcmToken = null WHERE u.fcmToken = :token AND u.id <> :userId")
    void removeFcmTokenFromOthers(@Param("userId") UUID userId, @Param("token") String token);

    @Modifying
    @Query("UPDATE User u SET u.profileImageUrl = :objectName WHERE u.id = :userId")
    void setProfileImage(@Param("userId") UUID userId, @Param("objectName") String objectName);

    @Modifying
    @Query("UPDATE User u SET u.locationSharing = :enabled WHERE u.id = :userId")
    void setLocationSharing(@Param("userId") UUID userId, @Param("enabled") boolean enabled);

    @Query("SELECT u.locationSharing FROM User u WHERE u.id = :userId")
    boolean isLocationSharing(@Param("userId") UUID userId);
}
