package com.iris.backend.dto;

// accessKey: Passwort oder Inhalt des QR-Codes. Bei Anfrage-Spots leer.
public record EnterSpotRequestDTO(String accessKey) {}
