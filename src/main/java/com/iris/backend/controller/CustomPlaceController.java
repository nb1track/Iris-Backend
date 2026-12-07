package com.iris.backend.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iris.backend.dto.*;
import com.iris.backend.dto.feed.GalleryFeedItemDTO; // NEUES DTO
import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.User;
import com.iris.backend.service.ChallengeService;
import com.iris.backend.service.CustomPlaceService;
import com.iris.backend.service.SpotAccessService;
import com.iris.backend.service.SpotPricing;
import com.iris.backend.service.GalleryFeedService; // NEUER SERVICE
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/custom-places")
public class CustomPlaceController {

    private final CustomPlaceService customPlaceService;
    private final GalleryFeedService galleryFeedService;
    private final ChallengeService challengeService;
    private final SpotAccessService spotAccessService;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public CustomPlaceController(CustomPlaceService customPlaceService,
                                 GalleryFeedService galleryFeedService,
                                 ChallengeService challengeService,
                                 SpotAccessService spotAccessService,
                                 ObjectMapper objectMapper,
                                 Validator validator) {
        this.customPlaceService = customPlaceService;
        this.galleryFeedService = galleryFeedService;
        this.challengeService = challengeService;
        this.spotAccessService = spotAccessService;
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    /**
     * Erstellt einen neuen Custom Place (Iris Spot) mit Cover-Bild.
     * Nutzt Multipart-Request:
     * - Teil 'data': JSON String von CreateCustomPlaceRequestDTO
     * - Teil 'image': Die Bilddatei
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<GalleryFeedItemDTO> createCustomPlace(
            @RequestPart("data") String dataJson,
            @RequestPart("image") MultipartFile coverImage,
            @AuthenticationPrincipal User currentUser) throws IOException {

        CustomPlace place = customPlaceService.createCustomPlace(
                parse(dataJson, CreateCustomPlaceRequestDTO.class), coverImage, currentUser);
        return ResponseEntity.status(HttpStatus.CREATED).body(galleryFeedService.getFeedItemForPlace(place));
    }

    /**
     * Holt die Teilnehmer eines Custom Place (User, die dort hochgeladen haben).
     */
    @GetMapping("/{placeId}/participants")
    public ResponseEntity<List<ParticipantDTO>> getParticipantsForPlace(
            @PathVariable UUID placeId,
            @AuthenticationPrincipal User currentUser) {

        return ResponseEntity.ok(customPlaceService.getParticipants(placeId, currentUser));
    }

    /** Preis für die Anzeige beim Erstellen. Bezahlung wird noch nicht geprüft. */
    @GetMapping("/price")
    public ResponseEntity<SpotPriceDTO> getPrice(
            @RequestParam @Min(SpotPricing.MIN_RADIUS) @Max(SpotPricing.MAX_RADIUS) int radiusMeters,
            @RequestParam @Min(1) @Max(SpotPricing.MAX_DAYS) int days,
            @RequestParam(defaultValue = "false") boolean trendingBoost) {

        return ResponseEntity.ok(new SpotPriceDTO(SpotPricing.price(radiusMeters, days, trendingBoost), "CHF"));
    }

    /**
     * Holt den Feed "Trending Spots".
     * Nutzt den neuen GalleryFeedService und das GalleryFeedItemDTO.
     */
    @GetMapping("/trending")
    public ResponseEntity<List<GalleryFeedItemDTO>> getTrendingSpots() {
        List<GalleryFeedItemDTO> trendingSpots = galleryFeedService.getTrendingSpots();
        return ResponseEntity.ok(trendingSpots);
    }


    /**
     * Holt den Feed "Meine erstellten Spots" für den eingeloggten User.
     * Nutzt den neuen GalleryFeedService und das GalleryFeedItemDTO.
     */
    @GetMapping("/my-spots")
    public ResponseEntity<List<GalleryFeedItemDTO>> getMyCreatedSpots(
            @AuthenticationPrincipal User currentUser) {

        List<GalleryFeedItemDTO> mySpots = galleryFeedService.getMyCreatedSpots(currentUser);
        return ResponseEntity.ok(mySpots);
    }

    /**
     * NEU: Holt alle Challenges für einen bestimmten Custom Place.
     * Entspricht GET /place/challenges?place_id=... aus challenges.md
     */
    @GetMapping("/{placeId}/challenges")
    public ResponseEntity<List<ChallengeDTO>> getChallengesForPlace(
            @PathVariable UUID placeId,
            @AuthenticationPrincipal User currentUser) {

        // Die user_id aus der Query (challenges.md) ist nicht nötig,
        // da wir den User sicher aus dem Token bekommen.
        List<ChallengeDTO> challenges = challengeService.getChallengesForPlace(placeId, currentUser);
        return ResponseEntity.ok(challenges);
    }

    /**
     * NEU: Lässt einen User einer Challenge beitreten.
     * Entspricht POST /place/challenges aus challenges.md
     */
    @PostMapping("/challenges/join")
    public ResponseEntity<Void> joinChallenge(
            @RequestBody @Valid JoinChallengeRequestDTO request,
            @AuthenticationPrincipal User currentUser) {

        // Die user_id im Body (challenges.md) ist nicht nötig,
        // da wir den User sicher aus dem Token bekommen.
        try {
            challengeService.joinChallenge(request, currentUser);
        } catch (DataIntegrityViolationException e) {
            // Doppelt getippt: der andere Request war schneller, man ist dabei
        }
        return ResponseEntity.ok().build();
    }

    /**
     * NEU: Holt den detaillierten Inhalt einer einzelnen Challenge.
     * (Entspricht GET /place/challenges?challenge_id=... aus challenge_content.md)
     */
    @GetMapping("/challenges/{challengeId}")
    public ResponseEntity<ChallengeContentDTO> getChallengeContent(
            @PathVariable UUID challengeId,
            @AuthenticationPrincipal User currentUser) {

        ChallengeContentDTO content = challengeService.getChallengeContent(challengeId, currentUser);
        return ResponseEntity.ok(content);
    }

    /**
     * Aktualisiert einen bestehenden Custom Place (Iris Spot).
     * Nur der Ersteller darf diese Aktion ausführen.
     */
    @PutMapping(value = "/{placeId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<GalleryFeedItemDTO> updateCustomPlace(
            @PathVariable UUID placeId,
            @RequestPart(value = "data", required = false) String dataJson,
            @RequestPart(value = "image", required = false) MultipartFile coverImage,
            @AuthenticationPrincipal User currentUser) throws IOException {

        CustomPlace place = customPlaceService.updateCustomPlace(placeId,
                parse(dataJson == null ? "{}" : dataJson, UpdateCustomPlaceRequestDTO.class), coverImage, currentUser);
        return ResponseEntity.ok(galleryFeedService.getFeedItemForPlace(place));
    }

    /** Löscht den Spot. Fotos bleiben bei ihren Uploadern. */
    @DeleteMapping("/{placeId}")
    public ResponseEntity<Void> deleteCustomPlace(@PathVariable UUID placeId, @AuthenticationPrincipal User currentUser) {
        customPlaceService.deleteCustomPlace(placeId, currentUser);
        return ResponseEntity.noContent().build();
    }

    // --- Zugang zu geschützten Spots ---

    /** Habe ich Zugang? NONE, PENDING oder GRANTED. */
    @GetMapping("/{placeId}/access")
    public ResponseEntity<SpotAccessDTO> getAccess(@PathVariable UUID placeId, @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(new SpotAccessDTO(spotAccessService.getStatus(placeId, currentUser)));
    }

    /** Passwort / QR-Code einlösen oder (bei Anfrage-Spots) Zugang anfragen. */
    @PostMapping("/{placeId}/access")
    public ResponseEntity<SpotAccessDTO> enter(@PathVariable UUID placeId,
                                               @RequestBody EnterSpotRequestDTO request,
                                               @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(new SpotAccessDTO(spotAccessService.enter(placeId, request.accessKey(), currentUser)));
    }

    /** Offene Anfragen (nur Besitzer). */
    @GetMapping("/{placeId}/access/requests")
    public ResponseEntity<List<UserDTO>> getAccessRequests(@PathVariable UUID placeId, @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(spotAccessService.getRequests(placeId, currentUser));
    }

    /** Anfrage annehmen (nur Besitzer). */
    @PutMapping("/{placeId}/access/requests/{userId}")
    public ResponseEntity<Void> acceptAccessRequest(@PathVariable UUID placeId, @PathVariable UUID userId,
                                                    @AuthenticationPrincipal User currentUser) {
        spotAccessService.acceptRequest(placeId, userId, currentUser);
        return ResponseEntity.noContent().build();
    }

    /** Anfrage ablehnen oder Zugang entziehen (nur Besitzer). */
    @DeleteMapping("/{placeId}/access/requests/{userId}")
    public ResponseEntity<Void> revokeAccess(@PathVariable UUID placeId, @PathVariable UUID userId,
                                             @AuthenticationPrincipal User currentUser) {
        spotAccessService.revoke(placeId, userId, currentUser);
        return ResponseEntity.noContent().build();
    }

    // --- Challenges verwalten ---

    /** Die feste Liste, aus der Besitzer auswählen. */
    @GetMapping("/challenge-definitions")
    public ResponseEntity<List<ChallengeDefinitionDTO>> getChallengeDefinitions() {
        return ResponseEntity.ok(challengeService.getDefinitions());
    }

    @PostMapping("/{placeId}/challenges")
    public ResponseEntity<ChallengeDTO> addChallenge(@PathVariable UUID placeId,
                                                     @RequestBody @Valid AddChallengeRequestDTO request,
                                                     @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(challengeService.addChallenge(placeId, request.challengeDefinitionId(), currentUser));
    }

    @DeleteMapping("/{placeId}/challenges/{challengeId}")
    public ResponseEntity<Void> removeChallenge(@PathVariable UUID placeId, @PathVariable UUID challengeId,
                                                @AuthenticationPrincipal User currentUser) {
        challengeService.removeChallenge(placeId, challengeId, currentUser);
        return ResponseEntity.noContent().build();
    }

    /**
     * Der Teil 'data' kommt als String, damit Clients dafür keinen Content-Type setzen müssen.
     * Deshalb greift @Valid hier nicht und wir validieren selbst.
     */
    private <T> T parse(String json, Class<T> type) {
        T dto;
        try {
            dto = objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid JSON in part 'data'.", e);
        }
        if (dto == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Part 'data' is empty.");
        }
        String errors = validator.validate(dto).stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().collect(Collectors.joining(", "));
        if (!errors.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, errors);
        }
        return dto;
    }
}
