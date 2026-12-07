package com.iris.backend.repository;

import com.iris.backend.model.PhotoLike;
import com.iris.backend.model.PhotoLikeId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PhotoLikeRepository extends JpaRepository<PhotoLike, PhotoLikeId> {
    // Dasselbe für mehrere Fotos in einer Abfrage. Fotos ohne Likes fehlen im Ergebnis.
    @Query("SELECT l.id.photoId AS photoId, COUNT(l) AS likes FROM PhotoLike l WHERE l.id.photoId IN :photoIds GROUP BY l.id.photoId")
    List<LikeCount> countByPhotoIds(@Param("photoIds") List<UUID> photoIds);

    @Modifying
    @Query(value = "INSERT INTO photo_likes (user_id, photo_id, liked_at) VALUES (:userId, :photoId, NOW()) ON CONFLICT DO NOTHING", nativeQuery = true)
    int add(@Param("photoId") UUID photoId, @Param("userId") UUID userId);

    @Modifying
    @Query("DELETE FROM PhotoLike l WHERE l.id.photoId = :photoId AND l.id.userId = :userId")
    int remove(@Param("photoId") UUID photoId, @Param("userId") UUID userId);

    @Modifying
    @Query("DELETE FROM PhotoLike l WHERE l.id.photoId = :photoId")
    void deleteByPhoto(@Param("photoId") UUID photoId);

    /** 1 beim ersten Mal, danach 0. */
    @Modifying
    @Query(value = "INSERT INTO photo_like_notifications (photo_id, user_id) VALUES (:photoId, :userId) ON CONFLICT DO NOTHING", nativeQuery = true)
    int markNotified(@Param("photoId") UUID photoId, @Param("userId") UUID userId);

    interface LikeCount {
        UUID getPhotoId();
        int getLikes();
    }
}