package com.iris.backend.service;

import com.google.firebase.messaging.*;
import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Inhalt der Push-Nachrichten: darauf verlässt sich die App. */
class FcmServiceTest {

    private final FcmService fcm = new FcmService();
    private final FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    private MockedStatic<FirebaseMessaging> firebase;
    private final User anna = new User();
    private final Photo photo = new Photo();

    @BeforeEach
    void setUp() throws Exception {
        firebase = mockStatic(FirebaseMessaging.class);
        firebase.when(FirebaseMessaging::getInstance).thenReturn(messaging);
        BatchResponse ok = mock(BatchResponse.class);
        when(messaging.sendEachForMulticast(any())).thenReturn(ok);
        anna.setId(UUID.randomUUID());
        anna.setUsername("anna");
        anna.setFcmToken("annas-token");
        photo.setId(UUID.randomUUID());
        photo.setStorageUrl("p.jpg");
        photo.setUploader(anna);
    }

    @AfterEach
    void tearDown() {
        firebase.close();
    }

    @Test
    void newPhoto() throws Exception {
        fcm.sendNewPhotoNotification(List.of("t1", "t2"), photo);
        MulticastMessage m = multicasts(1).get(0);
        assertThat(data(m)).containsEntry("type", "NEW_FRIEND_PHOTO").containsEntry("photoId", photo.getId().toString())
                .containsEntry("uploaderUsername", "anna");
        assertThat(tokens(m)).containsExactly("t1", "t2");
    }

    @Test
    void locationRequestNeverContainsAToken() throws Exception {
        fcm.sendLocationRefreshRequest(List.of("t1"), anna.getId());
        assertThat(data(multicasts(1).get(0))).isEqualTo(Map.of("type", "REQUEST_LOCATION", "requesterId", anna.getId().toString()));
    }

    @Test
    void moreThan500FriendsAreSplit() throws Exception {
        List<String> tokens = IntStream.range(0, 1001).mapToObj(i -> "t" + i).toList();
        fcm.sendNewPhotoNotification(tokens, photo);
        fcm.sendLocationRefreshRequest(tokens, anna.getId());
        assertThat(multicasts(6)).extracting(m -> tokens(m).size()).containsExactly(500, 500, 1, 500, 500, 1);
    }

    @Test
    void oneFailingBlockDoesNotStopTheOthers() throws Exception {
        FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
        when(messaging.sendEachForMulticast(any())).thenThrow(failure);
        fcm.sendNewPhotoNotification(IntStream.range(0, 501).mapToObj(i -> "t" + i).toList(), photo);
        multicasts(2);
    }

    @Test
    void locationResponse() throws Exception {
        fcm.sendLocationRefreshResponse("t", anna, 46.5, 7.5, "bild");
        assertThat(data(single())).isEqualTo(Map.of("type", "FRIEND_LOCATION_UPDATE", "friendId", anna.getId().toString(),
                "friendUsername", "anna", "latitude", "46.5", "longitude", "7.5", "friendProfileImageUrl", "bild"));
    }

    @Test
    void locationResponseWithoutImage() throws Exception {
        fcm.sendLocationRefreshResponse("t", anna, 46.5, 7.5, null);
        assertThat(data(single())).doesNotContainKey("friendProfileImageUrl");
    }

    @Test
    void ping() throws Exception {
        fcm.sendPingNotification("t", anna, "bild");
        assertThat(data(single())).containsEntry("type", "FRIEND_PING").containsEntry("senderId", anna.getId().toString())
                .containsEntry("senderUsername", "anna").containsEntry("senderProfileImageUrl", "bild").containsKey("timestamp");
    }

    @Test
    void pingWithoutImage() throws Exception {
        fcm.sendPingNotification("t", anna, null);
        assertThat(data(single())).doesNotContainKey("senderProfileImageUrl");
    }

    @Test
    void friendRequestAndLike() throws Exception {
        fcm.sendFriendNotification("t", "FRIEND_REQUEST", anna);
        assertThat(data(single())).isEqualTo(Map.of("type", "FRIEND_REQUEST", "userId", anna.getId().toString(), "username", "anna"));
        reset(messaging);
        fcm.sendPhotoLikedNotification("t", photo.getId(), anna);
        assertThat(data(single())).isEqualTo(Map.of("type", "PHOTO_LIKED", "photoId", photo.getId().toString(),
                "userId", anna.getId().toString(), "username", "anna"));
    }

    @Test
    void withoutTokenNothingIsSent() {
        fcm.sendNewPhotoNotification(List.of(), photo);
        fcm.sendLocationRefreshRequest(List.of(), anna.getId());
        for (String none : new String[]{null, ""}) {
            fcm.sendPingNotification(none, anna, null);
            fcm.sendFriendNotification(none, "FRIEND_REQUEST", anna);
            fcm.sendPhotoLikedNotification(none, photo.getId(), anna);
        }
        verifyNoInteractions(messaging);
    }

    @Test
    void failuresStayInside() throws Exception {
        FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
        when(messaging.send(any())).thenThrow(failure);
        when(messaging.sendEachForMulticast(any())).thenThrow(failure);
        assertThatCode(() -> {
            fcm.sendNewPhotoNotification(List.of("t"), photo);
            fcm.sendLocationRefreshRequest(List.of("t"), anna.getId());
            fcm.sendLocationRefreshResponse("t", anna, 1, 2, null);
            fcm.sendPingNotification("t", anna, null);
            fcm.sendFriendNotification("t", "FRIEND_REQUEST", anna);
            fcm.sendPhotoLikedNotification("t", photo.getId(), anna);
        }).doesNotThrowAnyException();
    }

    @Test
    void partialFailureIsTolerated() throws Exception {
        FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
        SendResponse bad = mock(SendResponse.class), good = mock(SendResponse.class);
        when(bad.getException()).thenReturn(failure);
        when(good.isSuccessful()).thenReturn(true);
        BatchResponse response = mock(BatchResponse.class);
        when(response.getFailureCount()).thenReturn(1);
        when(response.getResponses()).thenReturn(List.of(bad, good));
        when(messaging.sendEachForMulticast(any())).thenReturn(response);
        assertThatCode(() -> fcm.sendNewPhotoNotification(List.of("t1", "t2"), photo)).doesNotThrowAnyException();
    }

    private List<MulticastMessage> multicasts(int n) throws Exception {
        ArgumentCaptor<MulticastMessage> c = ArgumentCaptor.forClass(MulticastMessage.class);
        verify(messaging, times(n)).sendEachForMulticast(c.capture());
        return c.getAllValues();
    }

    private Message single() throws Exception {
        ArgumentCaptor<Message> c = ArgumentCaptor.forClass(Message.class);
        verify(messaging).send(c.capture());
        return c.getValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> data(Object message) {
        return (Map<String, String>) ReflectionTestUtils.getField(message, "data");
    }

    @SuppressWarnings("unchecked")
    private static List<String> tokens(MulticastMessage message) {
        return (List<String>) ReflectionTestUtils.getField(message, "tokens");
    }
}
