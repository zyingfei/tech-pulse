package com.techpulse.gateway.browser.ranking;

public final class DeterministicV1PolicyGate implements PolicyGate {
    public static final String ID = "deterministic_v1";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public SurfaceableCards surface(RankedCandidates candidates) {
        return new SurfaceableCards(candidates.candidates());
    }
}
