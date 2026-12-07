package com.iris.backend.service;

import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.iris.backend.repository.FriendshipRepository;
import com.iris.backend.repository.PhotoLikeRepository;
import com.iris.backend.repository.PhotoRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class PhotoLikeService {

    private final PhotoLikeRepository photoLikeRepository;
    private final PhotoRepository photoRepository;
    private final FriendshipRepository friendshipRepository;
    private final FcmService fcmService;

    public PhotoLikeService(PhotoLikeRepository photoLikeRepository,
                            PhotoRepository photoRepository,
                            FriendshipRepository friendshipRepository,
                            FcmService fcmService) {
        this.photoLikeRepository = photoLikeRepository;
        this.photoRepository = photoRepository;
        this.friendshipRepository = friendshipRepository;
        this.fcmService = fcmService;
    }

    @Transactional
    public void toggleLike(UUID photoId, User user) {
        Photo photo = photoRepository.findVisible(List.of(photoId), user.getId(), OffsetDateTime.now()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found."));
        if (photoLikeRepository.remove(photoId, user.getId()) > 0 || photoLikeRepository.add(photoId, user.getId()) == 0) {
            return;
        }
        User uploader = photo.getUploader();
        if (uploader.getId().equals(user.getId())) {
            return;
        }
        friendshipRepository.addInteractions(user.getId(), List.of(uploader.getId()), OffsetDateTime.now());
        if (photoLikeRepository.markNotified(photoId, user.getId()) > 0) { // nur beim ersten Mal
            fcmService.sendPhotoLikedNotification(uploader.getFcmToken(), photoId, user);
        }
    }
}
