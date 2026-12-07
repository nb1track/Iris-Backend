package com.iris.backend.repository;

import com.iris.backend.model.Friendship;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.FriendshipStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public interface FriendshipRepository extends JpaRepository<Friendship, UUID> {

    List<Friendship> findByUserOneAndStatusOrUserTwoAndStatus(User userOne, FriendshipStatus statusOne, User userTwo, FriendshipStatus statusTwo);

    // Findet alle Freundschafts-Beziehungen für einen bestimmten User
    List<Friendship> findByUserOneOrUserTwo(User userOne, User userTwo);

    /** Alle Freunde in einer Abfrage; die, mit denen man am meisten zu tun hat, zuerst. */
    @Query("""
        SELECT u FROM Friendship f
        JOIN User u ON u.id = CASE WHEN f.userOne.id = :userId THEN f.userTwo.id ELSE f.userOne.id END
        WHERE (f.userOne.id = :userId OR f.userTwo.id = :userId) AND f.status = 'ACCEPTED'
        ORDER BY f.interactionScore DESC, f.lastInteractedAt DESC NULLS LAST, f.createdAt ASC
    """)
    List<User> findFriends(@Param("userId") UUID userId);

    @Query("""
        SELECT CASE WHEN f.userOne.id = :userId THEN f.userTwo.id ELSE f.userOne.id END
        FROM Friendship f
        WHERE (f.userOne.id = :userId OR f.userTwo.id = :userId) AND f.status = 'ACCEPTED'
    """)
    Set<UUID> findFriendIds(@Param("userId") UUID userId);

    /** Offene Anfragen an mich, samt Absender. */
    @Query("""
        SELECT f FROM Friendship f JOIN FETCH f.actionUser a
        WHERE f.status = 'PENDING' AND a.id <> :userId AND (f.userOne.id = :userId OR f.userTwo.id = :userId)
        ORDER BY f.createdAt DESC
    """)
    List<Friendship> findReceivedRequests(@Param("userId") UUID userId);

    /** Offene Anfragen von mir, samt Empfänger. */
    @Query("""
        SELECT f FROM Friendship f JOIN FETCH f.userOne JOIN FETCH f.userTwo
        WHERE f.status = 'PENDING' AND f.actionUser.id = :userId
        ORDER BY f.createdAt DESC
    """)
    List<Friendship> findSentRequests(@Param("userId") UUID userId);

    /** Beziehung zwischen zwei Usern, egal in welchem Status. */
    @Query("""
        SELECT f FROM Friendship f
        WHERE (f.userOne.id = :a AND f.userTwo.id = :b) OR (f.userOne.id = :b AND f.userTwo.id = :a)
    """)
    Optional<Friendship> findBetween(@Param("a") UUID a, @Param("b") UUID b);

    // Nur bestätigte Freundschaften
    @Query("""
        SELECT f FROM Friendship f 
        WHERE ((f.userOne = :userA AND f.userTwo = :userB) 
           OR (f.userOne = :userB AND f.userTwo = :userA))
          AND f.status = 'ACCEPTED'
    """)
    Optional<Friendship> findFriendshipBetweenUsers(@Param("userA") User userA, @Param("userB") User userB);

    @Modifying
    @Query("UPDATE Friendship f SET f.interactionScore = f.interactionScore + 1, f.lastInteractedAt = :now WHERE f.id = :id")
    void addInteraction(@Param("id") UUID id, @Param("now") OffsetDateTime now);

    @Modifying
    @Query("""
        UPDATE Friendship f SET f.interactionScore = f.interactionScore + 1, f.lastInteractedAt = :now
        WHERE f.status = 'ACCEPTED'
          AND ((f.userOne.id = :userId AND f.userTwo.id IN :friendIds) OR (f.userTwo.id = :userId AND f.userOne.id IN :friendIds))
    """)
    void addInteractions(@Param("userId") UUID userId, @Param("friendIds") Collection<UUID> friendIds, @Param("now") OffsetDateTime now);
}
