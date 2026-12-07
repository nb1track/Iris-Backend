package com.iris.backend.dto;

import jakarta.validation.constraints.NotNull;

public record LocationSharingDTO(@NotNull Boolean enabled) {}
