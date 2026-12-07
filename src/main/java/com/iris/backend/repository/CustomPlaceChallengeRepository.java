package com.iris.backend.repository;

import com.iris.backend.model.CustomPlaceChallenge;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomPlaceChallengeRepository extends JpaRepository<CustomPlaceChallenge, UUID> {
    // Findet alle Challenges für einen Place
    @EntityGraph(attributePaths = "challengeDefinition")
    List<CustomPlaceChallenge> findByCustomPlaceIdOrderByCreatedAt(UUID customPlaceId);

    @EntityGraph(attributePaths = {"challengeDefinition", "customPlace"})
    Optional<CustomPlaceChallenge> findByIdAndCustomPlaceChallengesActivatedTrue(UUID id);

    boolean existsByCustomPlaceIdAndChallengeDefinitionId(UUID customPlaceId, Long challengeDefinitionId);

    boolean existsByIdAndCustomPlaceId(UUID id, UUID customPlaceId);

    @Query("SELECT c.id FROM CustomPlaceChallenge c WHERE c.customPlace.id = :placeId")
    List<UUID> findIdsByPlace(@Param("placeId") UUID placeId);
}
