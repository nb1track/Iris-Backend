package com.iris.backend.repository;

import com.iris.backend.model.Photo;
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

    // --- GOOGLE PLACES ---

    /**
     * 1. FÜR "PICTURES FROM OTHERS":
     * Findet öffentliche Fotos ANDERER Nutzer (excludeUserId).
     */
    @Query(value = """
WITH historical_points AS (
    SELECT
        (h ->> 'latitude')::float AS latitude,
        (h ->> 'longitude')::float AS longitude,
        (h ->> 'timestamp')::timestamptz AS "timestamp"
    FROM
        jsonb_array_elements(CAST(:historyJson AS jsonb)) AS h
)
SELECT DISTINCT ph.*
FROM
    photos ph
JOIN
    historical_points h ON ST_DWithin(
        (SELECT location FROM google_places WHERE id = :googlePlaceId),
        ST_MakePoint(h.longitude, h.latitude)::geography,
        500
    )
WHERE
    ph.google_place_id = :googlePlaceId
    AND (ph.visibility = 'PUBLIC' OR ph.visibility = 'VISIBLE_TO_ALL')
    AND ph.expires_at > NOW()
    AND NOT EXISTS (SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = ph.uploader_id AND b.blocked_id = :excludeUserId)
                       OR (b.blocked_id = ph.uploader_id AND b.blocker_id = :excludeUserId))
    AND ph.uploader_id != :excludeUserId  -- WICHTIG: Eigene Fotos ausschließen
    AND ph.uploaded_at BETWEEN (h."timestamp" - interval '5 hours') AND h."timestamp"
ORDER BY ph.uploaded_at DESC
""", nativeQuery = true)
    List<Photo> findPhotosForGooglePlaceMatchingHistoricalBatchFromOthers(
            @Param("googlePlaceId") Long googlePlaceId,
            @Param("historyJson") String historyJson,
            @Param("excludeUserId") UUID excludeUserId
    );

    /**
     * 2. FÜR "YOUR SHARED PHOTOS":
     * Findet NUR Fotos des aktuellen Nutzers (targetUserId).
     * Hier ist die Visibility egal, da es meine eigenen sind.
     */
    @Query(value = """
WITH historical_points AS (
    SELECT
        (h ->> 'latitude')::float AS latitude,
        (h ->> 'longitude')::float AS longitude,
        (h ->> 'timestamp')::timestamptz AS "timestamp"
    FROM
        jsonb_array_elements(CAST(:historyJson AS jsonb)) AS h
)
SELECT DISTINCT ph.*
FROM
    photos ph
JOIN
    historical_points h ON ST_DWithin(
        (SELECT location FROM google_places WHERE id = :googlePlaceId),
        ST_MakePoint(h.longitude, h.latitude)::geography,
        500
    )
WHERE
    ph.google_place_id = :googlePlaceId
    AND ph.uploader_id = :targetUserId -- WICHTIG: Nur meine Fotos
    AND ph.uploaded_at BETWEEN (h."timestamp" - interval '5 hours') AND h."timestamp"
ORDER BY ph.uploaded_at DESC
""", nativeQuery = true)
    List<Photo> findPhotosForGooglePlaceMatchingHistoricalBatchFromUser(
            @Param("googlePlaceId") Long googlePlaceId,
            @Param("historyJson") String historyJson,
            @Param("targetUserId") UUID targetUserId
    );


    // --- CUSTOM PLACES ---

    /**
     * 3. FÜR "PICTURES FROM OTHERS" (Custom Place):
     * KORRIGIERT: Benannte Parameter statt ?1, ?2
     */
    @Query(value = """
        WITH historical_points AS (
            SELECT
                (h ->> 'latitude')::float AS latitude,
                (h ->> 'longitude')::float AS longitude,
                (h ->> 'timestamp')::timestamptz AS "timestamp"
            FROM
                jsonb_array_elements(CAST(:historyJson AS jsonb)) AS h
        )
        SELECT DISTINCT ph.*
        FROM
            photos ph
        JOIN
            custom_places cp ON ph.custom_place_id = cp.id
        JOIN
            historical_points h ON ST_DWithin(
                cp.location,
                ST_MakePoint(h.longitude, h.latitude)::geography,
                cp.radius_meters
            )
        WHERE
            ph.custom_place_id = :customPlaceId
            AND (ph.visibility = 'PUBLIC' OR ph.visibility = 'VISIBLE_TO_ALL')
            AND ph.expires_at > NOW()
            AND NOT EXISTS (SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = ph.uploader_id AND b.blocked_id = :excludeUserId)
                       OR (b.blocked_id = ph.uploader_id AND b.blocker_id = :excludeUserId))
            AND ph.uploader_id != :excludeUserId
            AND ph.uploaded_at BETWEEN (h."timestamp" - interval '5 hours') AND h."timestamp"
        ORDER BY ph.uploaded_at DESC
    """, nativeQuery = true)
    List<Photo> findPhotosForCustomPlaceMatchingHistoricalBatchFromOthers(
            @Param("customPlaceId") UUID customPlaceId,
            @Param("historyJson") String historyJson,
            @Param("excludeUserId") UUID excludeUserId
    );

    /**
     * 4. FÜR "YOUR SHARED PHOTOS" (Custom Place):
     * KORRIGIERT: Benannte Parameter statt ?1, ?2
     */
    @Query(value = """
        WITH historical_points AS (
            SELECT
                (h ->> 'latitude')::float AS latitude,
                (h ->> 'longitude')::float AS longitude,
                (h ->> 'timestamp')::timestamptz AS "timestamp"
            FROM
                jsonb_array_elements(CAST(:historyJson AS jsonb)) AS h
        )
        SELECT DISTINCT ph.*
        FROM
            photos ph
        JOIN
            custom_places cp ON ph.custom_place_id = cp.id
        JOIN
            historical_points h ON ST_DWithin(
                cp.location,
                ST_MakePoint(h.longitude, h.latitude)::geography,
                cp.radius_meters
            )
        WHERE
            ph.custom_place_id = :customPlaceId
            AND ph.uploader_id = :targetUserId
            AND ph.uploaded_at BETWEEN (h."timestamp" - interval '5 hours') AND h."timestamp"
        ORDER BY ph.uploaded_at DESC
    """, nativeQuery = true)
    List<Photo> findPhotosForCustomPlaceMatchingHistoricalBatchFromUser(
            @Param("customPlaceId") UUID customPlaceId,
            @Param("historyJson") String historyJson,
            @Param("targetUserId") UUID targetUserId
    );

    /**
     * Die Fotos, die dieser User sehen darf:
     * eigene immer, an ihn als Freund gesendete immer (auch abgelaufene),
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
                            OR (f.userTwo.id = :viewerId AND f.userOne.id = p.uploader.id)))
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
               COUNT(DISTINCT uploader_id) AS participantCount,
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
                            OR (f.userTwo.id = :viewerId AND f.userOne.id = p.uploader.id)))
                AND (p.recipientsOnly = false OR :viewerId MEMBER OF p.recipientIds)))
        ORDER BY p.uploadedAt DESC
        """)
    List<Photo> findVisibleChallengePhotos(@Param("challengeId") UUID challengeId,
                                           @Param("viewerId") UUID viewerId,
                                           @Param("now") OffsetDateTime now);

    @Query("SELECT DISTINCT p.uploader FROM Photo p WHERE p.googlePlace.id = :googlePlaceId")
    List<User> findDistinctUploadersByGooglePlaceId(@Param("googlePlaceId") Long googlePlaceId);

}