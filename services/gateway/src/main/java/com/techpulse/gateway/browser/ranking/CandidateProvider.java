package com.techpulse.gateway.browser.ranking;

public interface CandidateProvider {
    String id();

    CandidateSet candidates();
}
