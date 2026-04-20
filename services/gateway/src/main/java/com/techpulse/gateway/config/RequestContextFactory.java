package com.techpulse.gateway.config;

import com.techpulse.gateway.generated.types.SchemaVersion;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.registry.FeatureRef;
import com.techpulse.proto.registry.ModelRef;
import com.techpulse.proto.registry.PolicyRef;
import com.techpulse.proto.registry.TaxonomyRef;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class RequestContextFactory {
    private final ControlPlaneProperties props;

    public RequestContextFactory(ControlPlaneProperties props) {
        this.props = props;
    }

    public RequestContext create() {
        return RequestContext.newBuilder()
                .setRequestId(UUID.randomUUID().toString())
                .setRankingPolicyRef(
                        PolicyRef.newBuilder()
                                .setKey(props.rankingPolicyKey())
                                .setVersionId(props.rankingPolicyVersion()))
                .setFeatureSetRef(
                        FeatureRef.newBuilder()
                                .setKey(props.featureSetKey())
                                .setVersionId(props.featureSetVersion()))
                .setModelRef(
                        ModelRef.newBuilder()
                                .setKey(props.modelKey())
                                .setVersionId(props.modelVersion()))
                .setTaxonomyVersionRef(
                        TaxonomyRef.newBuilder()
                                .setKey("default")
                                .setVersionId(props.taxonomyVersion()))
                .build();
    }

    public SchemaVersion schemaVersion() {
        SchemaVersion sv = new SchemaVersion();
        sv.setVersion("v1");
        sv.setActiveFeatureSet(props.featureSetKey());
        sv.setActiveTaxonomyVersion(props.taxonomyVersion());
        return sv;
    }
}
