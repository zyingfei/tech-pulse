package com.techpulse.entity.catalog.repository;

import com.techpulse.proto.catalog.Entity;
import java.util.List;

public record CatalogSearchResult(List<Entity> entities, int totalCount) {
    public CatalogSearchResult {
        entities = List.copyOf(entities);
    }
}
