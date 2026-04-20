package com.techpulse.entity.catalog.repository;

import com.techpulse.proto.catalog.Entity;
import java.util.List;
import java.util.Optional;

public class SeedCatalogRepository implements CatalogRepository {
    @Override
    public CatalogSearchResult searchEntities(String query, int limit, int offset) {
        return CatalogFixtures.search(query, limit, offset);
    }

    @Override
    public Optional<String> resolveAlias(String alias) {
        return CatalogFixtures.resolveAlias(alias);
    }

    @Override
    public Optional<Entity> getEntity(String id) {
        return CatalogFixtures.getEntity(id);
    }

    @Override
    public List<Entity> batchGetEntities(List<String> ids) {
        return CatalogFixtures.batchGetEntities(ids);
    }
}
