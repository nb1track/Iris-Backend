package com.iris.backend.service;

import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.iris.backend.repository.CustomPlaceRepository;
import com.iris.backend.repository.PhotoRepository;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/**
 * Löscht ein Konto mit allem, was dazugehört: Fotos, Likes, Freundschaften, eigene Spots.
 * Fotos anderer an diesen Spots bleiben bei ihren Uploadern.
 */
@Service
public class AccountDeletionService {

    private static final String MY_PHOTOS = "(SELECT p.id FROM Photo p WHERE p.uploader.id = :userId)";
    private static final String MY_PHOTOS_SQL = "(SELECT id FROM photos WHERE uploader_id = :userId)";

    private final EntityManager em;
    private final TransactionTemplate tx;
    private final PhotoRepository photoRepository;
    private final CustomPlaceRepository customPlaceRepository;
    private final CustomPlaceService customPlaceService;
    private final GcsStorageService gcsStorageService;
    private final FirebaseAuthService firebaseAuthService;
    private final String photosBucketName;
    private final String profileImagesBucketName;

    public AccountDeletionService(EntityManager em,
                                  TransactionTemplate tx,
                                  PhotoRepository photoRepository,
                                  CustomPlaceRepository customPlaceRepository,
                                  CustomPlaceService customPlaceService,
                                  GcsStorageService gcsStorageService,
                                  FirebaseAuthService firebaseAuthService,
                                  @Value("${gcs.bucket.photos.name}") String photosBucketName,
                                  @Value("${gcs.bucket.profile-images.name}") String profileImagesBucketName) {
        this.em = em;
        this.tx = tx;
        this.photoRepository = photoRepository;
        this.customPlaceRepository = customPlaceRepository;
        this.customPlaceService = customPlaceService;
        this.gcsStorageService = gcsStorageService;
        this.firebaseAuthService = firebaseAuthService;
        this.photosBucketName = photosBucketName;
        this.profileImagesBucketName = profileImagesBucketName;
    }

    /** Erst die Datenbank, dann Dateien und Login: scheitert die Datenbank, ist nichts verloren. */
    public void delete(User user) {
        List<String> files = photoRepository.findAllByUploader(user).stream().map(Photo::getStorageUrl).toList();
        List<CustomPlace> spots = customPlaceRepository.findAllByOwnerOrderByCreatedAtDesc(user);

        tx.executeWithoutResult(status -> deleteRows(user.getId(), spots));

        files.forEach(file -> gcsStorageService.deleteFile(photosBucketName, file));
        spots.forEach(spot -> gcsStorageService.deleteFile(photosBucketName, spot.getCoverImageUrl()));
        gcsStorageService.deleteFile(profileImagesBucketName, user.getProfileImageUrl());
        firebaseAuthService.deleteLogin(user.getFirebaseUid());
    }

    private void deleteRows(UUID userId, List<CustomPlace> spots) {
        spots.forEach(spot -> customPlaceService.deleteRows(spot.getId()));
        sql("UPDATE custom_places SET creator_id = owner_id WHERE creator_id = :userId", userId);

        sql("DELETE FROM photo_recipients WHERE user_id = :userId OR photo_id IN " + MY_PHOTOS_SQL, userId);
        sql("DELETE FROM photo_like_notifications WHERE user_id = :userId OR photo_id IN " + MY_PHOTOS_SQL, userId);
        jpql("DELETE FROM PhotoLike l WHERE l.id.userId = :userId OR l.id.photoId IN " + MY_PHOTOS, userId);
        jpql("DELETE FROM ChallengeCompletion c WHERE c.user.id = :userId OR c.photo.id IN " + MY_PHOTOS, userId);
        jpql("DELETE FROM ChallengeParticipant c WHERE c.id.userId = :userId", userId);
        jpql("DELETE FROM CustomPlaceAccess a WHERE a.id.userId = :userId", userId);
        jpql("DELETE FROM UserBlock b WHERE b.id.blockerId = :userId OR b.id.blockedId = :userId", userId);
        jpql("DELETE FROM Friendship f WHERE f.userOne.id = :userId OR f.userTwo.id = :userId", userId);
        jpql("DELETE FROM Photo p WHERE p.uploader.id = :userId", userId);
        jpql("DELETE FROM User u WHERE u.id = :userId", userId);
    }

    private void jpql(String query, UUID userId) {
        em.createQuery(query).setParameter("userId", userId).executeUpdate();
    }

    private void sql(String query, UUID userId) {
        em.createNativeQuery(query).setParameter("userId", userId).executeUpdate();
    }
}
