package com.iris.backend.service;

import com.iris.backend.dto.*;
import com.iris.backend.model.*;
import com.iris.backend.repository.*;
import com.iris.backend.repository.ChallengeCompletionRepository.FinishedCount;
import com.iris.backend.repository.PhotoLikeRepository.LikeCount;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Service
public class ChallengeService {

    private final SpotAccessService spotAccessService;
    private final ChallengeDefinitionRepository definitionRepository;
    private final CustomPlaceChallengeRepository challengeRepository;
    private final ChallengeParticipantRepository participantRepository;
    private final ChallengeCompletionRepository completionRepository;
    private final PhotoRepository photoRepository;
    private final PhotoLikeRepository photoLikeRepository;
    private final UserService userService;
    private final PhotoService photoService;

    public ChallengeService(SpotAccessService spotAccessService,
                            ChallengeDefinitionRepository definitionRepository,
                            CustomPlaceChallengeRepository challengeRepository,
                            ChallengeParticipantRepository participantRepository,
                            ChallengeCompletionRepository completionRepository,
                            PhotoRepository photoRepository,
                            PhotoLikeRepository photoLikeRepository,
                            UserService userService,
                            PhotoService photoService) {
        this.spotAccessService = spotAccessService;
        this.definitionRepository = definitionRepository;
        this.challengeRepository = challengeRepository;
        this.participantRepository = participantRepository;
        this.completionRepository = completionRepository;
        this.photoRepository = photoRepository;
        this.photoLikeRepository = photoLikeRepository;
        this.userService = userService;
        this.photoService = photoService;
    }

    @Transactional(readOnly = true)
    public List<ChallengeDTO> getChallengesForPlace(UUID placeId, User currentUser) {
        CustomPlace place = spotAccessService.requireAccess(placeId, currentUser);
        if (!place.isChallengesActivated()) {
            return List.of();
        }
        List<CustomPlaceChallenge> challenges = challengeRepository.findByCustomPlaceIdOrderByCreatedAt(placeId);
        if (challenges.isEmpty()) {
            return List.of();
        }

        List<UUID> ids = challenges.stream().map(CustomPlaceChallenge::getId).toList();
        Map<UUID, List<User>> participants = participantRepository.findByChallengeIds(ids).stream()
                .collect(Collectors.groupingBy(p -> p.getId().getPlaceChallengeId(),
                        Collectors.mapping(ChallengeParticipant::getUser, Collectors.toList())));
        Map<UUID, Long> finished = finishedCounts(ids);

        return challenges.stream().map(challenge -> {
            List<User> joined = participants.getOrDefault(challenge.getId(), List.of());
            return new ChallengeDTO(
                    challenge.getId(),
                    challenge.getChallengeDefinition().getName(),
                    progress(finished.getOrDefault(challenge.getId(), 0L), joined.size()),
                    challenge.getChallengeDefinition().getIconKey(),
                    contains(joined, currentUser),
                    joined.stream().map(userService::getUserProfile).toList()
            );
        }).toList();
    }

    @Transactional
    public void joinChallenge(JoinChallengeRequestDTO request, User currentUser) {
        CustomPlaceChallenge challenge = getActiveChallenge(request.challengeId());
        spotAccessService.requireAccess(challenge.getCustomPlace(), currentUser);
        spotAccessService.requireRunning(challenge.getCustomPlace());

        ChallengeParticipantId id = new ChallengeParticipantId(currentUser.getId(), challenge.getId());
        if (participantRepository.existsById(id)) {
            return;
        }
        ChallengeParticipant participant = new ChallengeParticipant();
        participant.setId(id);
        participant.setUser(currentUser);
        participant.setChallenge(challenge);
        participantRepository.save(participant);
    }

    @Transactional(readOnly = true)
    public ChallengeContentDTO getChallengeContent(UUID challengeId, User currentUser) {
        CustomPlaceChallenge challenge = getActiveChallenge(challengeId);
        spotAccessService.requireAccess(challenge.getCustomPlace(), currentUser);
        List<User> joined = participantRepository.findByChallengeIds(List.of(challengeId)).stream()
                .map(ChallengeParticipant::getUser).toList();
        long finished = finishedCounts(List.of(challengeId)).getOrDefault(challengeId, 0L);

        List<Photo> photos = photoRepository.findVisibleChallengePhotos(
                challengeId, currentUser.getId(), OffsetDateTime.now());
        Map<UUID, Integer> likes = photos.isEmpty() ? Map.of()
                : photoLikeRepository.countByPhotoIds(photos.stream().map(Photo::getId).toList()).stream()
                        .collect(Collectors.toMap(LikeCount::getPhotoId, LikeCount::getLikes));
        List<PhotoResponseDTO> images = photos.stream()
                .map(photo -> photoService.toPhotoResponseDTO(photo, likes.getOrDefault(photo.getId(), 0)))
                .toList();

        // Top 3 nach Likes
        AtomicInteger rank = new AtomicInteger(1);
        List<RankingItemDTO> ranking = images.stream()
                .sorted(Comparator.comparingInt(PhotoResponseDTO::likeCount).reversed())
                .limit(3)
                .map(dto -> new RankingItemDTO(
                        rank.getAndIncrement(),
                        dto.photoId(),
                        dto.storageUrl(),
                        dto.timestamp(),
                        dto.placeType(),
                        dto.googlePlaceId(),
                        dto.customPlaceId(),
                        dto.placeName(),
                        dto.userId(),
                        dto.username(),
                        dto.profileImageUrl(),
                        dto.likeCount()
                ))
                .toList();

        return new ChallengeContentDTO(
                challenge.getId(),
                challenge.getChallengeDefinition().getName(),
                progress(finished, joined.size()),
                challenge.getChallengeDefinition().getIconKey(),
                contains(joined, currentUser),
                images,
                ranking
        );
    }

    public List<ChallengeDefinitionDTO> getDefinitions() {
        return definitionRepository.findAll(Sort.by("name")).stream()
                .map(d -> new ChallengeDefinitionDTO(d.getId(), d.getName(), d.getIconKey())).toList();
    }

    @Transactional
    public ChallengeDTO addChallenge(UUID placeId, Long definitionId, User currentUser) {
        CustomPlace place = spotAccessService.requireOwner(placeId, currentUser);
        ChallengeDefinition definition = definitionRepository.findById(definitionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Challenge definition not found."));
        if (challengeRepository.existsByCustomPlaceIdAndChallengeDefinitionId(placeId, definitionId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Spot already has this challenge.");
        }
        CustomPlaceChallenge challenge = new CustomPlaceChallenge();
        challenge.setCustomPlace(place);
        challenge.setChallengeDefinition(definition);
        challengeRepository.save(challenge);
        return new ChallengeDTO(challenge.getId(), definition.getName(), 0, definition.getIconKey(), false, List.of());
    }

    @Transactional
    public void removeChallenge(UUID placeId, UUID challengeId, User currentUser) {
        spotAccessService.requireOwner(placeId, currentUser);
        if (!challengeRepository.existsByIdAndCustomPlaceId(challengeId, placeId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Challenge not found.");
        }
        delete(List.of(challengeId));
    }

    @Transactional
    public void deleteAllOfPlace(UUID placeId) {
        delete(challengeRepository.findIdsByPlace(placeId));
    }

    private void delete(List<UUID> challengeIds) {
        if (challengeIds.isEmpty()) {
            return;
        }
        completionRepository.deleteByChallengeIds(challengeIds);
        participantRepository.deleteByChallengeIds(challengeIds);
        challengeRepository.deleteAllByIdInBatch(challengeIds);
    }

    private CustomPlaceChallenge getActiveChallenge(UUID challengeId) {
        return challengeRepository.findByIdAndCustomPlaceChallengesActivatedTrue(challengeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Challenge not found."));
    }

    private Map<UUID, Long> finishedCounts(List<UUID> challengeIds) {
        return completionRepository.countFinishedParticipants(challengeIds).stream()
                .collect(Collectors.toMap(FinishedCount::getChallengeId, FinishedCount::getFinished));
    }

    private static boolean contains(List<User> users, User user) {
        return users.stream().anyMatch(u -> u.getId().equals(user.getId()));
    }

    private static int progress(long finished, int participantCount) {
        return participantCount == 0 ? 0 : (int) Math.round(100.0 * finished / participantCount);
    }
}
