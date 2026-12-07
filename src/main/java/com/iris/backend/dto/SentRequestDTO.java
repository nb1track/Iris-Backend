package com.iris.backend.dto;

import java.util.UUID;

public record SentRequestDTO(UUID friendshipId, UserDTO addressee) {}
