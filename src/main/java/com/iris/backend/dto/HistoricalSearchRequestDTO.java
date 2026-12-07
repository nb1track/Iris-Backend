package com.iris.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record HistoricalSearchRequestDTO(
        @Size(max = 10_080) List<@NotNull @Valid HistoricalPointDTO> history // 7 Tage x 1 Punkt pro Minute
) {}
