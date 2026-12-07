package com.iris.backend.repository;

import com.iris.backend.model.CustomPlaceAccess;
import com.iris.backend.model.CustomPlaceAccessId;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.SpotAccessStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomPlaceAccessRepository extends JpaRepository<CustomPlaceAccess, CustomPlaceAccessId> {

    @Query("SELECT a.status FROM CustomPlaceAccess a WHERE a.id.customPlaceId = :placeId AND a.id.userId = :userId")
    Optional<SpotAccessStatus> findStatus(@Param("placeId") UUID placeId, @Param("userId") UUID userId);

    @Query("""
        SELECT u FROM User u JOIN CustomPlaceAccess a ON a.id.userId = u.id
        WHERE a.id.customPlaceId = :placeId AND a.status = 'PENDING' ORDER BY a.createdAt
        """)
    List<User> findRequesters(@Param("placeId") UUID placeId);

    @Modifying @Transactional
    @Query(value = """
        INSERT INTO custom_place_access (custom_place_id, user_id, status, attempts, attempts_since, created_at)
        VALUES (:placeId, :userId, :status, 0, NOW(), NOW())
        ON CONFLICT (custom_place_id, user_id) DO UPDATE SET status = EXCLUDED.status
        """, nativeQuery = true)
    void setStatus(@Param("placeId") UUID placeId, @Param("userId") UUID userId, @Param("status") String status);

    /**
     * Zählt einen Passwort-Versuch: höchstens 5 pro 15 Minuten. Atomar, damit sich das Limit
     * nicht mit parallelen Requests umgehen lässt. Ergebnis 0 = Limit erreicht.
     */
    @Modifying @Transactional
    @Query(value = """
        INSERT INTO custom_place_access AS a (custom_place_id, user_id, status, attempts, attempts_since, created_at)
        VALUES (:placeId, :userId, 'NONE', 1, NOW(), NOW())
        ON CONFLICT (custom_place_id, user_id) DO UPDATE SET
            attempts = CASE WHEN a.attempts_since < NOW() - interval '15 minutes' THEN 1 ELSE a.attempts + 1 END,
            attempts_since = CASE WHEN a.attempts_since < NOW() - interval '15 minutes' THEN NOW() ELSE a.attempts_since END
        WHERE a.attempts < 5 OR a.attempts_since < NOW() - interval '15 minutes'
        """, nativeQuery = true)
    int registerAttempt(@Param("placeId") UUID placeId, @Param("userId") UUID userId);

    @Modifying @Transactional
    @Query("UPDATE CustomPlaceAccess a SET a.status = 'GRANTED' WHERE a.id.customPlaceId = :placeId AND a.id.userId = :userId AND a.status = 'PENDING'")
    int acceptRequest(@Param("placeId") UUID placeId, @Param("userId") UUID userId);

    @Modifying @Transactional
    @Query("UPDATE CustomPlaceAccess a SET a.status = 'NONE' WHERE a.id.customPlaceId = :placeId AND a.id.userId = :userId")
    void revoke(@Param("placeId") UUID placeId, @Param("userId") UUID userId);

    @Modifying @Transactional
    @Query("DELETE FROM CustomPlaceAccess a WHERE a.id.customPlaceId = :placeId")
    void deleteByPlace(@Param("placeId") UUID placeId);
}
