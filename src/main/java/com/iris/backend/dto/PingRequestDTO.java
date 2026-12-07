package com.iris.backend.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record PingRequestDTO(@NotNull UUID targetUserId) {}
