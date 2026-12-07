package com.iris.backend.repository;

import com.iris.backend.model.Photo;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import com.iris.backend.model.User;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface PhotoRepository extends JpaRepository<Photo, UUID> {

    /** Öffentliche Fotos anderer aus den 5 Stunden vor einem Besuch, neueste zuerst. Danach noch durch findVisible. */
    @Query(value = """
        WITH visits AS MATERIALIZED (
            SELECT h."timestamp" AS ts
            FROM jsonb_to_recordset(CAST(:historyJson AS jsonb)) AS h(latitude float, longitude float, "timestamp" timestamptz)
            JOIN google_places gp ON gp.id = :placeId
                AND ST_DWithin(gp.location, ST_MakePoint(h.longitude, h.latitude)::geography, COALESCE(gp.radius_meters, 100) + 50)
        )
        SELECT ph.id FROM photos ph
        WHERE ph.google_place_id = :placeId
          AND ph.visibility IN ('PUBLIC', 'VISIBLE_TO_ALL')
          AND ph.expires_at > NOW()
          AND ph.uploader_id <> :viewerId
          AND EXISTS (SELECT 1 FROM visits v WHERE ph.uploaded_at BETWEEN v.ts - interval '5 hours' AND v.ts)
        ORDER BY ph.uploaded_at DESC
        LIMIT 500
        """, nativeQuery = true)
    List<UUID> findIdsSeenAtGooglePlace(@Param("placeId") Long placeId, @Param("historyJson") String historyJson, @Param("viewerId") UUID viewerId);

    @Query(value = """
        WITH visits AS MATERIALIZED (
            SELECT h."timestamp" AS ts
            FROM jsonb_to_recordset(CAST(:historyJson AS jsonb)) AS h(latitude float, longitude float, "timestamp" timestamptz)
            JOIN custom_places cp ON cp.id = :placeId
                AND ST_DWithin(cp.location, ST_MakePoint(h.longitude, h.latitude)::geography, cp.radius_meters + 50)
        )
        SELECT ph.id FROM photos ph
        WHERE ph.custom_place_id = :placeId
          AND ph.visibility IN ('PUBLIC', 'VISIBLE_TO_ALL')
          AND ph.expires_at > NOW()
          AND ph.uploader_id <> :viewerId
          AND EXISTS (SELECT 1 FROM visits v WHERE ph.uploaded_at BETWEEN v.ts - interval '5 hours' AND v.ts)
        ORDER BY ph.uploaded_at DESC
        LIMIT 500
        """, nativeQuery = true)
    List<UUID> findIdsSeenAtCustomPlace(@Param("placeId") UUID placeId, @Param("historyJson") String historyJson, @Param("viewerId") UUID viewerId);

    // Eigene Fotos an einem Ort, auch abgelaufene
    @EntityGraph(attributePaths = {"uploader", "googlePlace"})
    List<Photo> findByUploaderIdAndGooglePlaceIdOrderByUploadedAtDesc(UUID uploaderId, Long googlePlaceId);

    @EntityGraph(attributePaths = {"uploader", "customPlace"})
    List<Photo> findByUploaderIdAndCustomPlaceIdOrderByUploadedAtDesc(UUID uploaderId, UUID customPlaceId);

    /**
     * Die Fotos, die dieser User sehen darf:
     * eigene immer, an ihn als Freund gesendete immer (abgelaufene nur, wenn sie nach der Anfrage kamen),
     * am Ort sichtbare bis zum Ablauf, wenn er Zugang zum Ort hat und niemand den anderen blockiert.
     */
    @Query("""
        SELECT p FROM Photo p
        JOIN FETCH p.uploader
        LEFT JOIN FETCH p.googlePlace g
        LEFT JOIN FETCH p.customPlace c
        WHERE p.id IN :ids
          AND (p.uploader.id = :viewerId
            OR (p.visibility <> 'PUBLIC'
                AND EXISTS (SELECT 1 FROM Friendship f
                        WHERE f.status = 'ACCEPTED'
                          AND ((f.userOne.id = :viewerId AND f.userTwo.id = p.uploader.id)
                            OR (f.userTwo.id = :viewerId AND f.userOne.id = p.uploader.id))
                          AND (p.expiresAt > :now OR p.uploadedAt >= f.createdAt))
                AND (p.recipientsOnly = false OR :viewerId MEMBER OF p.recipientIds))
            OR (p.visibility <> 'FRIENDS'
                AND p.expiresAt > :now
                AND (g.id IS NOT NULL
                  OR c.accessType = 'PUBLIC'
                  OR c.owner.id = :viewerId
                  OR EXISTS (SELECT 1 FROM CustomPlaceAccess a
                             WHERE a.id.customPlaceId = c.id AND a.id.userId = :viewerId AND a.status = 'GRANTED'))
                AND NOT EXISTS (SELECT 1 FROM UserBlock b
                                WHERE (b.id.blockerId = :viewerId AND b.id.blockedId = p.uploader.id)
                                   OR (b.id.blockedId = :viewerId AND b.id.blockerId = p.uploader.id))))
        """)
    List<Photo> findVisible(@Param("ids") Collection<UUID> ids, @Param("viewerId") UUID viewerId, @Param("now") OffsetDateTime now);

    List<Photo> findAllByUploader(User uploader);

    @Query("SELECT u FROM User u WHERE u.id IN (SELECT p.uploader.id FROM Photo p WHERE p.customPlace.id = :placeId) ORDER BY u.username")
    List<User> findUploadersByCustomPlaceId(@Param("placeId") UUID placeId);

    /**
     * Foto-Zahlen für mehrere Spots in einer Abfrage. Spots ohne Fotos fehlen im Ergebnis.
     * includePrivate: zählt auch Fotos nur für Freunde. Das Cover ist nie ein solches Foto.
     */
    @Query(value = """
        SELECT custom_place_id AS placeId,
               COUNT(DISTINCT uploader_id) AS participantCount,
               COUNT(*) FILTER (WHERE active AND (visible OR :includePrivate)) AS photoCount,
               MAX(uploaded_at) FILTER (WHERE active AND (visible OR :includePrivate)) AS newestPhotoTimestamp,
               (ARRAY_AGG(storage_url ORDER BY uploaded_at DESC) FILTER (WHERE active AND visible))[1] AS coverObjectName
        FROM (SELECT p.*, p.expires_at > NOW() AND NOT EXISTS (SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = p.uploader_id AND b.blocked_id = :viewerId)
                       OR (b.blocked_id = p.uploader_id AND b.blocker_id = :viewerId)) AS active, visibility IN ('PUBLIC', 'VISIBLE_TO_ALL') AS visible
              FROM photos p WHERE custom_place_id IN (:placeIds)) ph
        GROUP BY custom_place_id
        """, nativeQuery = true)
    List<SpotStats> findSpotStats(@Param("placeIds") List<UUID> placeIds, @Param("includePrivate") boolean includePrivate, @Param("viewerId") UUID viewerId);

    /** Dasselbe für Google-Orte, immer ohne Fotos nur für Freunde. */
    @Query(value = """
        SELECT google_place_id AS placeId,
               COUNT(DISTINCT uploader_id) FILTER (WHERE active) AS participantCount,
               COUNT(*) FILTER (WHERE active) AS photoCount,
               MAX(uploaded_at) FILTER (WHERE active) AS newestPhotoTimestamp,
               (ARRAY_AGG(storage_url ORDER BY uploaded_at DESC) FILTER (WHERE active))[1] AS coverObjectName
        FROM (SELECT p.*, p.expires_at > NOW() AND NOT EXISTS (SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = p.uploader_id AND b.blocked_id = :viewerId)
                       OR (b.blocked_id = p.uploader_id AND b.blocker_id = :viewerId)) AND visibility IN ('PUBLIC', 'VISIBLE_TO_ALL') AS active
              FROM photos p WHERE google_place_id IN (:placeIds)) ph
        GROUP BY google_place_id
        """, nativeQuery = true)
    List<GooglePlaceStats> findGooglePlaceStats(@Param("placeIds") List<Long> placeIds, @Param("viewerId") UUID viewerId);

    interface PhotoStats {
        long getParticipantCount();
        long getPhotoCount();
        java.time.Instant getNewestPhotoTimestamp();
        String getCoverObjectName();
    }

    interface SpotStats extends PhotoStats {
        UUID getPlaceId();
    }

    interface GooglePlaceStats extends PhotoStats {
        Long getPlaceId();
    }

    @Modifying
    @Query("UPDATE Photo p SET p.customPlace = null WHERE p.customPlace.id = :placeId")
    void detachFromCustomPlace(@Param("placeId") UUID placeId);

    /** Nicht abgelaufene Fotos einer Challenge, die dieser User sehen darf. Neueste zuerst. */
    @Query("""
        SELECT p FROM ChallengeCompletion c
        JOIN c.photo p
        JOIN FETCH p.uploader
        LEFT JOIN FETCH p.customPlace
        LEFT JOIN FETCH p.googlePlace
        WHERE c.challenge.id = :challengeId
          AND p.expiresAt > :now
          AND (p.uploader.id = :viewerId
            OR (p.visibility IN ('PUBLIC', 'VISIBLE_TO_ALL')
                AND NOT EXISTS (SELECT 1 FROM UserBlock b
                                WHERE (b.id.blockerId = :viewerId AND b.id.blockedId = p.uploader.id)
                                   OR (b.id.blockedId = :viewerId AND b.id.blockerId = p.uploader.id)))
            OR (p.visibility <> 'PUBLIC'
                AND EXISTS (SELECT 1 FROM Friendship f
                        WHERE f.status = 'ACCEPTED'
                          AND ((f.userOne.id = :viewerId AND f.userTwo.id = p.uploader.id)
                            OR (f.userTwo.id = :viewerId AND f.userOne.id = p.uploader.id))
                          AND (p.expiresAt > :now OR p.uploadedAt >= f.createdAt))
                AND (p.recipientsOnly = false OR :viewerId MEMBER OF p.recipientIds)))
        ORDER BY p.uploadedAt DESC
        """)
    List<Photo> findVisibleChallengePhotos(@Param("challengeId") UUID challengeId,
                                           @Param("viewerId") UUID viewerId,
                                           @Param("now") OffsetDateTime now);

    @Query("""
        SELECT u FROM User u WHERE u.id IN (
            SELECT p.uploader.id FROM Photo p
            WHERE p.googlePlace.id = :placeId
              AND p.expiresAt > :now
              AND (p.uploader.id = :viewerId
                OR (p.visibility <> 'FRIENDS' AND NOT EXISTS (SELECT 1 FROM UserBlock b
                                WHERE (b.id.blockerId = :viewerId AND b.id.blockedId = p.uploader.id)
                                   OR (b.id.blockedId = :viewerId AND b.id.blockerId = p.uploader.id)))
                OR (p.visibility <> 'PUBLIC' AND EXISTS (SELECT 1 FROM Friendship f
                        WHERE f.status = 'ACCEPTED'
                          AND ((f.userOne.id = :viewerId AND f.userTwo.id = p.uploader.id)
                            OR (f.userTwo.id = :viewerId AND f.userOne.id = p.uploader.id))
                          AND (p.expiresAt > :now OR p.uploadedAt >= f.createdAt))
                AND (p.recipientsOnly = false OR :viewerId MEMBER OF p.recipientIds))))
        ORDER BY u.username
        """)
    List<User> findGooglePlaceParticipants(@Param("placeId") Long placeId, @Param("viewerId") UUID viewerId, @Param("now") OffsetDateTime now);

    /** Alles, was Freunde mir gesendet haben. */
    @Query("""
        SELECT p FROM Photo p
        JOIN FETCH p.uploader
        LEFT JOIN FETCH p.googlePlace
        LEFT JOIN FETCH p.customPlace
        WHERE p.visibility <> 'PUBLIC'
          AND p.uploadedAt < :before
          AND EXISTS (SELECT 1 FROM Friendship f
                        WHERE f.status = 'ACCEPTED'
                          AND ((f.userOne.id = :viewerId AND f.userTwo.id = p.uploader.id)
                            OR (f.userTwo.id = :viewerId AND f.userOne.id = p.uploader.id))
                          AND (p.expiresAt > :now OR p.uploadedAt >= f.createdAt))
                AND (p.recipientsOnly = false OR :viewerId MEMBER OF p.recipientIds)
        ORDER BY p.uploadedAt DESC
        """)
    List<Photo> findFromFriends(@Param("viewerId") UUID viewerId, @Param("now") OffsetDateTime now,
                                @Param("before") OffsetDateTime before, Limit limit);
}
