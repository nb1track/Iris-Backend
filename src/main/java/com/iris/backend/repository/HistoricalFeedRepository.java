package com.iris.backend.repository;

import com.iris.backend.dto.feed.GalleryFeedItemDTO;
import com.iris.backend.dto.feed.GalleryPlaceType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface HistoricalFeedRepository extends JpaRepository<com.iris.backend.model.Photo, UUID> {

    /**
     * Orte, an denen man laut Verlauf war, mit den noch nicht abgelaufenen Fotos aus den 5 Stunden vor dem Besuch.
     * Das ST_DWithin mit fixen 1050 m (= maximaler Radius eines Orts + 50 m Kreis um den User) ist nur da, damit der räumliche Index greift.
     */
    @Query(value = """
        WITH points AS (
            SELECT ST_SetSRID(ST_MakePoint(h.longitude, h.latitude), 4326)::geography AS geog, h."timestamp" AS ts
            FROM jsonb_to_recordset(CAST(:historyJson AS jsonb)) AS h(latitude float, longitude float, "timestamp" timestamptz)
        ),
        visits AS (
            SELECT gp.id AS google_id, NULL::uuid AS custom_id, pt.ts
            FROM points pt JOIN google_places gp
              ON ST_DWithin(gp.location, pt.geog, 1050) AND ST_DWithin(gp.location, pt.geog, COALESCE(gp.radius_meters, 100) + 50)
            UNION ALL
            SELECT NULL, cp.id, pt.ts
            FROM points pt JOIN custom_places cp
              ON ST_DWithin(cp.location, pt.geog, 1050) AND ST_DWithin(cp.location, pt.geog, cp.radius_meters + 50)
            WHERE cp.is_live OR cp.scheduled_live_at <= NOW()
        ),
        seen AS (
            SELECT ph.google_place_id, ph.custom_place_id,
                   COUNT(*) AS photo_count,
                   MAX(ph.uploaded_at) AS newest,
                   (ARRAY_AGG(ph.storage_url ORDER BY ph.uploaded_at DESC))[1] AS latest_photo
            FROM photos ph
            WHERE ph.visibility IN ('PUBLIC', 'VISIBLE_TO_ALL')
              AND ph.expires_at > NOW()
              AND NOT EXISTS (SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = ph.uploader_id AND b.blocked_id = :viewerId)
                       OR (b.blocked_id = ph.uploader_id AND b.blocker_id = :viewerId))
              AND (EXISTS (SELECT 1 FROM visits v WHERE v.google_id = ph.google_place_id
                             AND ph.uploaded_at BETWEEN v.ts - interval '5 hours' AND v.ts)
                OR EXISTS (SELECT 1 FROM visits v WHERE v.custom_id = ph.custom_place_id
                             AND ph.uploaded_at BETWEEN v.ts - interval '5 hours' AND v.ts))
            GROUP BY ph.google_place_id, ph.custom_place_id
        )
        SELECT CASE WHEN cp.id IS NULL THEN 'GOOGLE_POI' ELSE 'IRIS_SPOT' END AS placeType,
               COALESCE(cp.name, gp.name) AS name,
               ST_Y(COALESCE(cp.location, gp.location)::geometry) AS latitude,
               ST_X(COALESCE(cp.location, gp.location)::geometry) AS longitude,
               -- Geschützte Spots zeigen nie ein Nutzerfoto als Cover
               CASE WHEN COALESCE(cp.access_type, 'PUBLIC') = 'PUBLIC'
                    THEN COALESCE(cp.cover_image_url, s.latest_photo) ELSE cp.cover_image_url END AS coverImageUrl,
               s.photo_count AS photoCount,
               s.newest AS newestPhotoTimestamp,
               gp.id AS googlePlaceId,
               cp.id AS customPlaceId,
               gp.address AS address,
               COALESCE(cp.radius_meters, gp.radius_meters, 0) AS radiusMeters,
               cp.access_type AS accessType,
               COALESCE(cp.is_trending, FALSE) AS isTrending,
               TRUE AS isLive,
               cp.expires_at AS expiresAt,
               (SELECT COUNT(DISTINCT x.uploader_id) FROM photos x
                WHERE x.custom_place_id = cp.id
                   OR (x.google_place_id = gp.id AND x.expires_at > NOW() AND x.visibility IN ('PUBLIC', 'VISIBLE_TO_ALL')
                       AND NOT EXISTS (SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = x.uploader_id AND b.blocked_id = :viewerId)
                       OR (b.blocked_id = x.uploader_id AND b.blocker_id = :viewerId)))) AS participantCount,
               o.id::text AS ownerId,
               o.username AS ownerUsername,
               o.profile_image_url AS ownerProfileImageUrl
        FROM seen s
        LEFT JOIN google_places gp ON gp.id = s.google_place_id
        LEFT JOIN custom_places cp ON cp.id = s.custom_place_id
        LEFT JOIN users o ON o.id = cp.owner_id
        ORDER BY s.newest DESC
        LIMIT 100
    """, nativeQuery = true)
    List<GalleryFeedItemDTOProjection> findHistoricalFeed(
            @Param("historyJson") String historyJson, @Param("viewerId") UUID viewerId
    );

    interface GalleryFeedItemDTOProjection {
        GalleryPlaceType getPlaceType();
        String getName();
        double getLatitude();
        double getLongitude();
        String getCoverImageUrl();
        long getPhotoCount();
        java.time.Instant getNewestPhotoTimestamp();
        Long getGooglePlaceId();
        UUID getCustomPlaceId();
        String getAddress();
        Integer getRadiusMeters();
        String getAccessType();
        boolean getIsTrending();
        boolean getIsLive();
        java.time.Instant getExpiresAt();
        Long getParticipantCount();
        String getOwnerId();
        String getOwnerUsername();
        String getOwnerProfileImageUrl();
    }
}