package com.iris.backend.repository;

import com.iris.backend.model.User;
import com.iris.backend.model.UserBlock;
import com.iris.backend.model.UserBlockId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface UserBlockRepository extends JpaRepository<UserBlock, UserBlockId> {

    /** Hat einer der beiden den anderen blockiert? */
    @Query("""
        SELECT COUNT(b) > 0 FROM UserBlock b
        WHERE (b.id.blockerId = :a AND b.id.blockedId = :b) OR (b.id.blockerId = :b AND b.id.blockedId = :a)
        """)
    boolean existsBetween(@Param("a") UUID a, @Param("b") UUID b);

    @Query("SELECT u FROM User u JOIN UserBlock b ON b.id.blockedId = u.id WHERE b.id.blockerId = :userId ORDER BY u.username")
    List<User> findBlockedBy(@Param("userId") UUID userId);

    @Modifying
    @Query(value = "INSERT INTO user_blocks (blocker_id, blocked_id, created_at) VALUES (:blocker, :blocked, NOW()) ON CONFLICT DO NOTHING", nativeQuery = true)
    void block(@Param("blocker") UUID blocker, @Param("blocked") UUID blocked);

    @Modifying
    @Query("DELETE FROM UserBlock b WHERE b.id.blockerId = :blocker AND b.id.blockedId = :blocked")
    void unblock(@Param("blocker") UUID blocker, @Param("blocked") UUID blocked);
}
