package com.iris.backend.repository;

import com.iris.backend.model.ChallengeParticipant;
import com.iris.backend.model.ChallengeParticipantId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface ChallengeParticipantRepository extends JpaRepository<ChallengeParticipant, ChallengeParticipantId> {
    // Alle Teilnehmer (samt User) für mehrere Challenges in einer Abfrage
    @Query("SELECT cp FROM ChallengeParticipant cp JOIN FETCH cp.user WHERE cp.challenge.id IN :challengeIds ORDER BY cp.joinedAt")
    List<ChallengeParticipant> findByChallengeIds(@Param("challengeIds") List<UUID> challengeIds);

    @Modifying
    @Query("DELETE FROM ChallengeParticipant x WHERE x.challenge.id IN :challengeIds")
    void deleteByChallengeIds(@Param("challengeIds") List<UUID> challengeIds);
}
