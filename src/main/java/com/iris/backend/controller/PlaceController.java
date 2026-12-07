package com.iris.backend.controller;

import com.iris.backend.dto.HistoricalSearchRequestDTO;
import com.iris.backend.dto.ParticipantDTO;
import com.iris.backend.dto.PhotoResponseDTO;
import com.iris.backend.dto.feed.GalleryFeedItemDTO;
import com.iris.backend.model.User;
import com.iris.backend.service.GalleryFeedService;
import com.iris.backend.service.GoogleApiService;
import com.iris.backend.service.PhotoService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/places")
public class PlaceController {

    private final PhotoService photoService;
    private final GalleryFeedService galleryFeedService;
    private final GoogleApiService googleApiService;

    public PlaceController(PhotoService photoService, GalleryFeedService galleryFeedService, GoogleApiService googleApiService) {
        this.photoService = photoService;
        this.galleryFeedService = galleryFeedService;
        this.googleApiService = googleApiService;
    }

    /** Google-Orte und Iris Spots, an denen man gerade ist. */
    @GetMapping("/taggable")
    public List<GalleryFeedItemDTO> getTaggablePlaces(@AuthenticationPrincipal User user,
                                                      @RequestParam @DecimalMin("-90") @DecimalMax("90") double latitude,
                                                      @RequestParam @DecimalMin("-180") @DecimalMax("180") double longitude) {
        googleApiService.refreshArea(latitude, longitude, user);
        return galleryFeedService.getTaggablePlaces(latitude, longitude);
    }

    // --- Google-Orte ---

    /** Fotos anderer, die man laut Standortverlauf sehen darf. */
    @PostMapping("/google-places/{placeId}/historical-photos")
    public List<PhotoResponseDTO> getGooglePlacePhotos(@AuthenticationPrincipal User user, @PathVariable Long placeId,
                                                       @RequestBody @Valid HistoricalSearchRequestDTO request) {
        return photoService.getGooglePlacePhotos(placeId, request.history(), user);
    }

    @GetMapping("/google-places/{placeId}/my-photos")
    public List<PhotoResponseDTO> getMyGooglePlacePhotos(@AuthenticationPrincipal User user, @PathVariable Long placeId) {
        return photoService.getMyGooglePlacePhotos(placeId, user);
    }

    @GetMapping("/google-places/{placeId}/participants")
    public List<ParticipantDTO> getGooglePlaceParticipants(@AuthenticationPrincipal User user, @PathVariable Long placeId) {
        return googleApiService.getParticipants(placeId, user);
    }

    // --- Iris Spots ---

    /** Fotos anderer, die man laut Standortverlauf sehen darf. */
    @PostMapping("/custom-places/{placeId}/historical-photos")
    public List<PhotoResponseDTO> getCustomPlacePhotos(@AuthenticationPrincipal User user, @PathVariable UUID placeId,
                                                       @RequestBody @Valid HistoricalSearchRequestDTO request) {
        return photoService.getCustomPlacePhotos(placeId, request.history(), user);
    }

    @GetMapping("/custom-places/{placeId}/my-photos")
    public List<PhotoResponseDTO> getMyCustomPlacePhotos(@AuthenticationPrincipal User user, @PathVariable UUID placeId) {
        return photoService.getMyCustomPlacePhotos(placeId, user);
    }
}
