package com.techpulse.entity.catalog.repository;

import com.techpulse.proto.catalog.Entity;
import java.util.List;
import java.util.Optional;

public interface CatalogRepository {
    CatalogSearchResult searchEntities(String query, int limit, int offset);

    Optional<String> resolveAlias(String alias);

    Optional<Entity> getEntity(String id);

    List<Entity> batchGetEntities(List<String> ids);
}
