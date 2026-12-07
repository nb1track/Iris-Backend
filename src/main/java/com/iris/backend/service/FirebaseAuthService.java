package com.iris.backend.service;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.FirebaseToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Die Aufrufe bei Firebase Auth; in Tests ersetzt. */
@Service
public class FirebaseAuthService {

    private static final Logger logger = LoggerFactory.getLogger(FirebaseAuthService.class);

    /** Prüft einen "Bearer ..."-Header. */
    public FirebaseToken verify(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing token.");
        }
        try {
            return FirebaseAuth.getInstance().verifyIdToken(authHeader.substring(7));
        } catch (FirebaseAuthException | IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid token.", e);
        }
    }

    /** Löscht das Login. Ein Fehler hier ist unkritisch: ohne Konto in unserer Datenbank ist das Login wertlos. */
    public void deleteLogin(String uid) {
        try {
            FirebaseAuth.getInstance().deleteUser(uid);
        } catch (FirebaseAuthException | IllegalArgumentException e) {
            logger.error("Could not delete Firebase login", e);
        }
    }
}
