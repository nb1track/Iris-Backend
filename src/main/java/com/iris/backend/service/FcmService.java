package com.iris.backend.service;

import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.google.firebase.messaging.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Profile("!test")
public class FcmService {

    private static final Logger logger = LoggerFactory.getLogger(FcmService.class);

    @Async
    public void sendNewPhotoNotification(List<String> tokens, Photo photo) {
        if (tokens.isEmpty()) {
            return;
        }

        // MulticastMessage ist weiterhin korrekt, aber wir nutzen die neue Send-Methode
        MulticastMessage message = MulticastMessage.builder()
                .putAllData(Map.of(
                        "type", "NEW_FRIEND_PHOTO",
                        "photoId", photo.getId().toString(),
                        "storageUrl", photo.getStorageUrl(),
                        "uploaderUsername", photo.getUploader().getUsername()
                ))
                .addAllTokens(tokens)
                .build();
        try {
            // WICHTIG: sendEachForMulticast statt sendMulticast verwenden!
            // sendEachForMulticast nutzt die HTTP v1 API.
            BatchResponse response = FirebaseMessaging.getInstance().sendEachForMulticast(message);

            logger.info("Successfully sent FCM message to {} devices.", response.getSuccessCount());

            if (response.getFailureCount() > 0) {
                logger.warn("Failed to send FCM message to {} devices.", response.getFailureCount());
                // Optional: Fehleranalyse für einzelne Tokens
                response.getResponses().forEach(r -> {
                   if (!r.isSuccessful()) logger.error("Failure: {}", r.getException().getMessage());
                });
            }
        } catch (FirebaseMessagingException e) {
            logger.error("Error sending FCM message via HTTP v1", e);
        }
    }

    /**
     * Sendet eine "Bitte-sende-mir-deinen-Standort"-Anfrage mit HOHER PRIORITÄT.
     */
    @Async
    public void sendLocationRefreshRequest(List<String> friendTokens, UUID requesterId) {
        if (friendTokens.isEmpty()) {
            return;
        }

        // 1. Android Konfiguration: Hohe Priorität, um Doze Mode zu durchbrechen
        AndroidConfig androidConfig = AndroidConfig.builder()
                .setPriority(AndroidConfig.Priority.HIGH)
                .setTtl(0) // 0 = Sofort zustellen oder gar nicht (verhindert alte Pushes)
                .build();

        // 2. iOS (APNs) Konfiguration: content-available = 1 weckt die App leise auf
        ApnsConfig apnsConfig = ApnsConfig.builder()
                .setAps(Aps.builder()
                        .setContentAvailable(true) // WICHTIG für Silent Push auf iOS
                        .build())
                .putHeader("apns-priority", "10") // 10 = Sofort / High
                .build();

        MulticastMessage message = MulticastMessage.builder()
                .putAllData(Map.of(
                        "type", "REQUEST_LOCATION",
                        "requesterId", requesterId.toString()
                ))
                .setAndroidConfig(androidConfig) // Hinzufügen
                .setApnsConfig(apnsConfig)       // Hinzufügen
                .addAllTokens(friendTokens)
                .build();

        try {
            BatchResponse response = FirebaseMessaging.getInstance().sendEachForMulticast(message);
            logger.info("Standortanfrage mit HOHEM PRIO an {} Geräte gesendet.", response.getSuccessCount());
        } catch (FirebaseMessagingException e) {
            logger.error("Fehler beim Senden der Standortanfrage", e);
        }
    }

    @Async
    public void sendLocationRefreshResponse(String targetToken, User friend, double latitude, double longitude, String profileImageUrl) {
        Map<String, String> data = new java.util.HashMap<>();
        data.put("type", "FRIEND_LOCATION_UPDATE");
        data.put("friendId", friend.getId().toString());
        data.put("friendUsername", friend.getUsername());
        data.put("latitude", String.valueOf(latitude));
        data.put("longitude", String.valueOf(longitude));

        // NEU: Bild mitsenden
        if (profileImageUrl != null) {
            data.put("friendProfileImageUrl", profileImageUrl);
        }

        Message message = Message.builder()
                .putAllData(data)
                .setToken(targetToken)
                .build();

        try {
            String response = FirebaseMessaging.getInstance().send(message);
            logger.info("Standort-Antwort von {} gesendet: {}", friend.getUsername(), response);
        } catch (FirebaseMessagingException e) {
            logger.error("Fehler beim Senden der Standort-Antwort", e);
        }
    }

    /**
     * Sends a "ping" notification to a specific target user.
     */
    @Async
    public void sendPingNotification(String targetToken, User sender, String senderProfileUrl) {
        if (targetToken == null || targetToken.isEmpty()) return;

        Map<String, String> data = new java.util.HashMap<>();
        data.put("type", "FRIEND_PING");
        data.put("senderId", sender.getId().toString());
        data.put("senderUsername", sender.getUsername());
        data.put("timestamp", java.time.OffsetDateTime.now().toString());

        if (senderProfileUrl != null) {
            data.put("senderProfileImageUrl", senderProfileUrl);
        }

        // OPTIMIERUNG: Da es nur EIN Token ist, nutzen wir Message statt MulticastMessage.
        // Das ist effizienter und nutzt direkt die Einzel-API.
        Message message = Message.builder()
                .setToken(targetToken) // setToken statt addToken
                .putAllData(data)
                .build();

        try {
            FirebaseMessaging.getInstance().send(message); // send() statt sendMulticast()
            logger.info("Sent PING from {} to token ending in ...{}", sender.getUsername(), targetToken.substring(Math.max(0, targetToken.length() - 6)));
        } catch (FirebaseMessagingException e) {
            logger.error("Error sending Ping FCM", e);
        }
    }

    /** type: FRIEND_REQUEST oder FRIEND_ACCEPTED */
    @Async
    public void sendFriendNotification(String targetToken, String type, User from) {
        if (targetToken == null || targetToken.isBlank()) return;
        try {
            FirebaseMessaging.getInstance().send(Message.builder()
                    .setToken(targetToken)
                    .putAllData(Map.of("type", type, "userId", from.getId().toString(), "username", from.getUsername()))
                    .build());
        } catch (FirebaseMessagingException e) {
            logger.error("Error sending {} FCM", type, e);
        }
    }

    @Async
    public void sendPhotoLikedNotification(String targetToken, UUID photoId, User from) {
        if (targetToken == null || targetToken.isBlank()) return;
        try {
            FirebaseMessaging.getInstance().send(Message.builder()
                    .setToken(targetToken)
                    .putAllData(Map.of("type", "PHOTO_LIKED", "photoId", photoId.toString(),
                            "userId", from.getId().toString(), "username", from.getUsername()))
                    .build());
        } catch (FirebaseMessagingException e) {
            logger.error("Error sending PHOTO_LIKED FCM", e);
        }
    }
}
