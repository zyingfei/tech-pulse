package com.techpulse.gateway.browser.ranking;

public final class DeterministicV1CandidateProvider implements CandidateProvider {
    public static final String ID = "deterministic_v1";

    private final CandidateSet candidateSet;

    public DeterministicV1CandidateProvider(CandidateSet candidateSet) {
        this.candidateSet = candidateSet;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public CandidateSet candidates() {
        return candidateSet;
    }
}
