package com.iris.backend.service;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.FirebaseToken;
import com.iris.backend.config.FirebaseConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class FirebaseAuthServiceTest {

    private final FirebaseAuthService service = new FirebaseAuthService();
    private final FirebaseAuth auth = mock(FirebaseAuth.class);
    private MockedStatic<FirebaseAuth> firebase;

    @BeforeEach
    void setUp() {
        firebase = mockStatic(FirebaseAuth.class);
        firebase.when(FirebaseAuth::getInstance).thenReturn(auth);
    }

    @AfterEach
    void tearDown() {
        firebase.close();
    }

    @Test
    void verifiesTheBareToken() throws Exception {
        FirebaseToken token = mock(FirebaseToken.class);
        when(auth.verifyIdToken("abc")).thenReturn(token);
        assertThat(service.verify("Bearer abc")).isSameAs(token);
    }

    @Test
    void everythingElseIs401() throws Exception {
        for (String bad : new String[]{null, "", "abc", "Basic abc", "bearer abc"}) {
            assertThatThrownBy(() -> service.verify(bad)).hasMessageContaining("401");
        }
        verifyNoInteractions(auth);
        when(auth.verifyIdToken("abgelaufen")).thenThrow(mock(FirebaseAuthException.class));
        when(auth.verifyIdToken("")).thenThrow(new IllegalArgumentException());
        assertThatThrownBy(() -> service.verify("Bearer abgelaufen")).hasMessageContaining("401");
        assertThatThrownBy(() -> service.verify("Bearer ")).hasMessageContaining("401");
    }

    @Test
    void deletesLoginAndToleratesFailure() throws Exception {
        service.deleteLogin("uid");
        verify(auth).deleteUser("uid");
        doThrow(mock(FirebaseAuthException.class)).when(auth).deleteUser("uid");
        assertThatCode(() -> service.deleteLogin("uid")).doesNotThrowAnyException();
    }

    @Test
    void startFailsClearlyWithoutServiceAccount() {
        FirebaseConfig config = new FirebaseConfig();
        for (String none : new String[]{null, ""}) {
            ReflectionTestUtils.setField(config, "firebaseServiceAccountJson", none);
            assertThatThrownBy(config::initializeFirebase).isInstanceOf(IllegalStateException.class).hasMessageContaining("SPRING_APPLICATION_JSON");
        }
    }
}
