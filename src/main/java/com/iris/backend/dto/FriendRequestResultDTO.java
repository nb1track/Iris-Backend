package com.iris.backend.dto;

import com.iris.backend.model.enums.FriendshipStatus;

import java.util.UUID;

// status = ACCEPTED, wenn der andere vorher schon angefragt hatte
public record FriendRequestResultDTO(UUID friendshipId, FriendshipStatus status) {}
