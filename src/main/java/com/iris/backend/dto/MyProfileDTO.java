package com.iris.backend.dto;

import java.util.UUID;

public record MyProfileDTO(UUID id, String username, String firstname, String lastname, String profileImageUrl) {}
