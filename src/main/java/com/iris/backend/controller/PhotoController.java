package com.iris.backend.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iris.backend.dto.PhotoResponseDTO;
import com.iris.backend.dto.PhotoUploadRequestDTO;
import com.iris.backend.dto.PhotoUploadResponse;
import com.iris.backend.model.User;
import com.iris.backend.service.PhotoLikeService;
import com.iris.backend.service.PhotoService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/photos")
public class PhotoController {

    private final PhotoService photoService;
    private final PhotoLikeService photoLikeService;
    private final ObjectMapper objectMapper;

    public PhotoController(PhotoService photoService, PhotoLikeService photoLikeService, ObjectMapper objectMapper) {
        this.photoService = photoService;
        this.photoLikeService = photoLikeService;
        this.objectMapper = objectMapper;
    }

    /** metadata: ein PhotoUploadRequestDTO als JSON. */
    @PostMapping(consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    public PhotoUploadResponse uploadPhoto(@AuthenticationPrincipal User user,
                                           @RequestPart("file") MultipartFile file,
                                           @RequestPart("metadata") String metadata) throws IOException {
        PhotoUploadRequestDTO request = parse(metadata, new TypeReference<>() {});
        return new PhotoUploadResponse(photoService.upload(List.of(file), Collections.singletonList(request), user).get(0));
    }

    /** Bis zu 10 Fotos; metadata: JSON-Array in derselben Reihenfolge. Alle oder keines. */
    @PostMapping(value = "/batch-upload", consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    public List<PhotoUploadResponse> uploadPhotos(@AuthenticationPrincipal User user,
                                                  @RequestParam("files") List<MultipartFile> files,
                                                  @RequestParam("metadata") String metadata) throws IOException {
        List<PhotoUploadRequestDTO> requests = parse(metadata, new TypeReference<>() {});
        return photoService.upload(files, requests, user).stream().map(PhotoUploadResponse::new).toList();
    }

    /** Lädt mehrere Fotos; nicht sichtbare fehlen in der Antwort. */
    @PostMapping("/batch")
    public List<PhotoResponseDTO> getPhotosByIds(@AuthenticationPrincipal User user, @RequestBody List<UUID> photoIds) {
        return photoService.getPhotoDTOsByIds(photoIds, user);
    }

    /** Fotos von Freunden, neueste zuerst, 50 pro Seite. Nächste Seite: before = timestamp des letzten Fotos. */
    @GetMapping("/friends")
    public List<PhotoResponseDTO> getFriendsPhotos(@AuthenticationPrincipal User user,
                                                   @RequestParam(required = false)
                                                   @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime before) {
        return photoService.getFriendsPhotos(before, user);
    }

    @DeleteMapping("/{photoId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePhoto(@AuthenticationPrincipal User user, @PathVariable UUID photoId) {
        photoService.deletePhoto(photoId, user);
    }

    @PostMapping("/{photoId}/toggle-like")
    public void toggleLike(@AuthenticationPrincipal User user, @PathVariable UUID photoId) {
        photoLikeService.toggleLike(photoId, user);
    }

    private <T> T parse(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "metadata is not valid JSON.");
        }
    }
}
