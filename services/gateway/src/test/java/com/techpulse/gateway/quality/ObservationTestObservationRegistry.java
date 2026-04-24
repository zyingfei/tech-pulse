package com.techpulse.gateway.quality;

import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;

final class ObservationTestObservationRegistry {
    private ObservationTestObservationRegistry() {}

    static TestObservationRegistry create() {
        return TestObservationRegistry.create();
    }

    static void assertBrowserAnnotateTree(TestObservationRegistry registry) {
        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.browser.annotate")
                .that()
                .hasBeenStopped();
        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.browser.annotate.infer_entities");
        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.browser.annotate.fetch_related");
        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.browser.annotate.fetch_recommendations");
        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.browser.annotate.assemble_response");
    }
}
