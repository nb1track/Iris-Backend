package com.iris.backend.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.sql.SQLException;

/** Gleichzeitige Änderungen und Werte, die die Datenbank ablehnt, sind keine Serverfehler. */
@RestControllerAdvice
public class DatabaseErrorAdvice {

    private static final Logger logger = LoggerFactory.getLogger(DatabaseErrorAdvice.class);

    @ExceptionHandler({DataIntegrityViolationException.class, ConcurrencyFailureException.class})
    ProblemDetail handle(Exception e) {
        logger.warn("Database rejected request", e);
        // SQL-Fehlerklasse 22: ungültiger Wert (z.B. Nullzeichen, Datum ausserhalb des Bereichs)
        boolean invalidValue = NestedExceptionUtils.getMostSpecificCause(e) instanceof SQLException sql
                && sql.getSQLState() != null && sql.getSQLState().startsWith("22");
        return invalidValue ? ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid value.")
                : ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Changed by another request. Please try again.");
    }
}
