package com.techpulse.gateway.browser.linking;

import java.util.List;

public record Anchor(
        String entityId, float confidence, List<String> evidence, List<Mention> linkedMentions) {}
