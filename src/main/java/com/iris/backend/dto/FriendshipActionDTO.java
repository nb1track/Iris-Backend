package com.iris.backend.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

// Für Annehmen und Ablehnen
public record FriendshipActionDTO(@NotNull UUID friendshipId) {}
