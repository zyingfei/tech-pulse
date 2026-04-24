package com.techpulse.gateway.browser.ranking;

public interface PolicyGate {
    String id();

    SurfaceableCards surface(RankedCandidates candidates);
}
