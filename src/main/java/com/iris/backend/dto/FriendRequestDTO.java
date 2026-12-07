package com.iris.backend.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record FriendRequestDTO(@NotNull UUID addresseeId) {}
