package com.iris.backend.repository;

import com.iris.backend.model.ChallengeCompletion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface ChallengeCompletionRepository extends JpaRepository<ChallengeCompletion, UUID> {
    // Wie viele der angemeldeten Teilnehmer haben die Challenge mindestens einmal abgeschlossen?
    @Query("""
        SELECT c.challenge.id AS challengeId, COUNT(DISTINCT c.user.id) AS finished
        FROM ChallengeCompletion c
        WHERE c.challenge.id IN :challengeIds
          AND EXISTS (SELECT 1 FROM ChallengeParticipant p WHERE p.challenge = c.challenge AND p.user = c.user)
        GROUP BY c.challenge.id
        """)
    List<FinishedCount> countFinishedParticipants(@Param("challengeIds") List<UUID> challengeIds);

    @Modifying
    @Query("DELETE FROM ChallengeCompletion x WHERE x.challenge.id IN :challengeIds")
    void deleteByChallengeIds(@Param("challengeIds") List<UUID> challengeIds);

    @Modifying
    @Query("DELETE FROM ChallengeCompletion x WHERE x.photo.id = :photoId")
    void deleteByPhoto(@Param("photoId") UUID photoId);

    interface FinishedCount {
        UUID getChallengeId();
        long getFinished();
    }
}
