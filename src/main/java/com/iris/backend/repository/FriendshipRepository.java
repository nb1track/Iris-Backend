package com.iris.backend.repository;

import com.iris.backend.model.Friendship;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.FriendshipStatus;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public interface FriendshipRepository extends JpaRepository<Friendship, UUID> {

    // Diese Methode hattest du schon für die Freundesliste
    List<Friendship> findByUserOneAndStatusOrUserTwoAndStatus(User userOne, FriendshipStatus statusOne, User userTwo, FriendshipStatus statusTwo);

    // Diese beiden Methoden sind NEU und werden für die offenen Anfragen gebraucht
    List<Friendship> findByUserOneAndStatusAndActionUserNot(User userOne, FriendshipStatus status, User actionUser);
    List<Friendship> findByUserTwoAndStatusAndActionUserNot(User userTwo, FriendshipStatus status, User actionUser);

    // Findet alle Freundschafts-Beziehungen für einen bestimmten User
    List<Friendship> findByUserOneOrUserTwo(User userOne, User userTwo);

    // Diese Methode hattest du schon, um doppelte Anfragen zu verhindern
    boolean existsByUserOneAndUserTwo(User userOne, User userTwo);

    @Query("""
        SELECT f FROM Friendship f 
        WHERE (f.userOne = :user OR f.userTwo = :user) 
          AND f.status = 'ACCEPTED' 
        ORDER BY f.interactionScore DESC, f.lastInteractedAt DESC NULLS LAST, f.createdAt ASC
    """)
    List<Friendship> findFriendsSortedByInteraction(@Param("user") User user);

    @Query("""
        SELECT CASE WHEN f.userOne.id = :userId THEN f.userTwo.id ELSE f.userOne.id END
        FROM Friendship f
        WHERE (f.userOne.id = :userId OR f.userTwo.id = :userId) AND f.status = 'ACCEPTED'
    """)
    Set<UUID> findFriendIds(@Param("userId") UUID userId);

    // Hilfsmethode, um die Freundschaft zwischen zwei spezifischen Usern zu finden (für das Update)
    @Query("""
        SELECT f FROM Friendship f 
        WHERE ((f.userOne = :userA AND f.userTwo = :userB) 
           OR (f.userOne = :userB AND f.userTwo = :userA))
          AND f.status = 'ACCEPTED'
    """)
    Optional<Friendship> findFriendshipBetweenUsers(@Param("userA") User userA, @Param("userB") User userB);
}