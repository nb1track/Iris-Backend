package com.iris.backend.model.enums;

public enum SpotAccessStatus {
    NONE,    // kein Zugang (evtl. schon falsche Passwörter eingegeben)
    PENDING, // Anfrage gestellt
    GRANTED
}
