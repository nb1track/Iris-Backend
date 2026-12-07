package com.iris.backend.dto;

import jakarta.validation.constraints.NotNull;

public record AddChallengeRequestDTO(@NotNull Long challengeDefinitionId) {}
