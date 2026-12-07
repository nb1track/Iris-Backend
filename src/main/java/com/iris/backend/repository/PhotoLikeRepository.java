package com.iris.backend.repository;

import com.iris.backend.model.PhotoLike;
import com.iris.backend.model.PhotoLikeId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PhotoLikeRepository extends JpaRepository<PhotoLike, PhotoLikeId> {
    // Zählt, wie viele Likes ein bestimmtes Foto hat.
    int countByIdPhotoId(UUID photoId);

    // Dasselbe für mehrere Fotos in einer Abfrage. Fotos ohne Likes fehlen im Ergebnis.
    @Query("SELECT l.id.photoId AS photoId, COUNT(l) AS likes FROM PhotoLike l WHERE l.id.photoId IN :photoIds GROUP BY l.id.photoId")
    List<LikeCount> countByPhotoIds(@Param("photoIds") List<UUID> photoIds);

    interface LikeCount {
        UUID getPhotoId();
        int getLikes();
    }
}