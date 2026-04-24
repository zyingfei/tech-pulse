package com.techpulse.gateway.browser.ranking;

import java.util.List;

public record SurfaceableCards(List<RankedCandidates.RankedCandidate> cards) {
    public SurfaceableCards {
        cards = List.copyOf(cards == null ? List.of() : cards);
    }
}
