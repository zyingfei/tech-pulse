package com.techpulse.gateway.browser.linking;

import java.util.List;

public record EntityLinkingResult(
        List<Mention> mentions,
        List<Anchor> anchors,
        List<UnresolvedTechSpan> unresolvedTechEntities) {}
