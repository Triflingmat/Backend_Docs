package com.knowledgebase.shared;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record ReadVisibility(UUID id, boolean visibleInRead) {
    public record Update(@NotNull Boolean visibleInRead) {}
}
