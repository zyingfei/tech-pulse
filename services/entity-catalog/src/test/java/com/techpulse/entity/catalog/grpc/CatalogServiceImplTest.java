package com.techpulse.entity.catalog.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.entity.catalog.repository.SeedCatalogRepository;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.ResolveAliasRequest;
import com.techpulse.proto.catalog.ResolveAliasResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CatalogServiceImplTest {
    private final CatalogServiceImpl service = new CatalogServiceImpl(new SeedCatalogRepository());

    @Test
    void searchEntitiesReturnsExactlyKubernetesForKubernetesQuery() {
        RecordingObserver<SearchEntitiesResponse> observer = new RecordingObserver<>();

        service.searchEntities(
                SearchEntitiesRequest.newBuilder().setQuery("kubernetes").build(), observer);

        assertThat(observer.value.get()).isNotNull();
        assertThat(observer.value.get().getResultsCount()).isEqualTo(1);
        Entity entity = observer.value.get().getResults(0).getEntity();
        assertThat(entity.getId()).isEqualTo("kubernetes");
        assertThat(entity.getCanonicalName()).isEqualTo("Kubernetes");
        assertThat(entity.getAliasesList()).containsExactly("k8s");
        assertThat(entity.getMaturityRef().getKey()).isEqualTo("mature");
        assertThat(observer.value.get().getTotalCount()).isEqualTo(1);
    }

    @Test
    void resolveAliasMapsK8sToKubernetes() {
        RecordingObserver<ResolveAliasResponse> observer = new RecordingObserver<>();

        service.resolveAlias(ResolveAliasRequest.newBuilder().setAlias("k8s").build(), observer);

        assertThat(observer.value.get()).isNotNull();
        assertThat(observer.value.get().getFound()).isTrue();
        assertThat(observer.value.get().getCanonicalId()).isEqualTo("kubernetes");
    }

    private static final class RecordingObserver<T> implements StreamObserver<T> {
        private final AtomicReference<T> value = new AtomicReference<>();

        @Override
        public void onNext(T value) {
            this.value.set(value);
        }

        @Override
        public void onError(Throwable t) {
            throw new AssertionError(t);
        }

        @Override
        public void onCompleted() {}
    }
}
