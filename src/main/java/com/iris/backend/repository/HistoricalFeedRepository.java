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

    @Query(value = """
        WITH historical_points AS (
            SELECT
                (value ->> 'latitude')::float AS latitude,
                (value ->> 'longitude')::float AS longitude,
                (value ->> 'timestamp')::timestamptz AS timestamp
            FROM jsonb_array_elements(CAST(:historyJson AS jsonb))
        ),
        
        -- 1. Finde alle passenden Google POI Fotos
        google_photos AS (
            SELECT DISTINCT
                p.id AS photo_id,
                p.storage_url,
                p.uploaded_at,
                gp.id::text AS place_id,
                gp.name,
                gp.address,
                ST_Y(gp.location::geometry) AS latitude,
                ST_X(gp.location::geometry) AS longitude,
                'GOOGLE_POI' AS place_type,
                gp.radius_meters,
                NULL::text AS access_type,
                FALSE AS is_trending,
                TRUE AS is_live,
                NULL::timestamptz AS expires_at,
                NULL::text AS custom_cover_image,
                -- NEU: Zählt die einzigartigen Uploader für diesen Google Place
                (SELECT COUNT(DISTINCT ph_sub.uploader_id)
                 FROM photos ph_sub
                 WHERE ph_sub.google_place_id = gp.id)::bigint AS participant_count,
                NULL::text AS owner_id,
                NULL::text AS owner_username,
                NULL::text AS owner_profile_image_url
            FROM photos p
            JOIN google_places gp ON p.google_place_id = gp.id
            JOIN historical_points h ON ST_DWithin(
                gp.location,
                ST_MakePoint(h.longitude, h.latitude)::geography,
                gp.radius_meters
            )
            WHERE (p.visibility = 'PUBLIC' OR p.visibility = 'VISIBLE_TO_ALL')
              AND p.uploaded_at BETWEEN (h.timestamp - interval '5 hours') AND h.timestamp
        ),
        
        -- 2. Finde alle passenden Custom Place Fotos
        custom_photos AS (
            SELECT DISTINCT
                p.id AS photo_id,
                p.storage_url,
                p.uploaded_at,
                cp.id::text AS place_id,
                cp.name,
                NULL::text AS address,
                ST_Y(cp.location::geometry) AS latitude,
                ST_X(cp.location::geometry) AS longitude,
                'IRIS_SPOT' AS place_type,
                cp.radius_meters,
                cp.access_type,
                cp.is_trending,
                (cp.is_live OR COALESCE(cp.scheduled_live_at <= NOW(), FALSE)) AS is_live,
                cp.expires_at,
                cp.cover_image_url AS custom_cover_image,
                -- NEU: Zählt die einzigartigen Uploader für diesen Custom Place
                (SELECT COUNT(DISTINCT ph_sub.uploader_id)
                 FROM photos ph_sub
                 WHERE ph_sub.custom_place_id = cp.id)::bigint AS participant_count,
                u.id::text AS owner_id,
                u.username AS owner_username,
                u.profile_image_url AS owner_profile_image_url
            FROM photos p
            JOIN custom_places cp ON p.custom_place_id = cp.id
            JOIN users u ON cp.owner_id = u.id
            JOIN historical_points h ON ST_DWithin(
                cp.location,
                ST_MakePoint(h.longitude, h.latitude)::geography,
                cp.radius_meters
            )
            WHERE (p.visibility = 'PUBLIC' OR p.visibility = 'VISIBLE_TO_ALL')
              AND p.uploaded_at BETWEEN (h.timestamp - interval '5 hours') AND h.timestamp
        ),
        
        -- 3. Kombiniere beide Foto-Listen
        all_photos AS (
            SELECT * FROM google_photos
            UNION ALL
            SELECT * FROM custom_photos
        ),
        
        -- 4. Gruppiere die Fotos nach Ort
        grouped_places AS (
            SELECT
                place_id,
                place_type,
                name,
                address,
                latitude,
                longitude,
                COALESCE(radius_meters, 0) AS radius_meters,
                access_type,
                is_trending,
                is_live,
                expires_at,
                custom_cover_image,
                MAX(participant_count) AS participant_count,
                COUNT(photo_id) AS photo_count,
                (ARRAY_AGG(storage_url ORDER BY uploaded_at DESC))[1] AS latest_user_photo,
                MAX(uploaded_at) AS newest_photo_timestamp,
                MAX(owner_id) AS owner_id,
                MAX(owner_username) AS owner_username,
                MAX(owner_profile_image_url) AS owner_profile_image_url
            FROM all_photos
            GROUP BY 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12
        )

        -- 5. Finale Selektion
        SELECT
            place_type AS placeType,
            name,
            latitude,
            longitude,
            -- Geschützte Spots zeigen nie ein Nutzerfoto als Cover
            CASE WHEN COALESCE(access_type, 'PUBLIC') = 'PUBLIC'
                 THEN COALESCE(custom_cover_image, latest_user_photo)
                 ELSE custom_cover_image END AS coverImageUrl,
            photo_count AS photoCount,
            newest_photo_timestamp::timestamptz AS newestPhotoTimestamp,
            CASE WHEN place_type = 'GOOGLE_POI' THEN place_id::bigint ELSE NULL END AS googlePlaceId,
            CASE WHEN place_type = 'IRIS_SPOT' THEN place_id::uuid ELSE NULL END AS customPlaceId,
            address,
            radius_meters AS radiusMeters,
            access_type AS accessType,
            is_trending AS isTrending,
            is_live AS isLive,
            expires_at::timestamptz AS expiresAt,
            participant_count AS participantCount,
            owner_id AS ownerId,
            owner_username AS ownerUsername,
            owner_profile_image_url AS ownerProfileImageUrl
        FROM grouped_places
        ORDER BY newest_photo_timestamp DESC
    """, nativeQuery = true)
    List<GalleryFeedItemDTOProjection> findHistoricalFeed(
            @Param("historyJson") String historyJson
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