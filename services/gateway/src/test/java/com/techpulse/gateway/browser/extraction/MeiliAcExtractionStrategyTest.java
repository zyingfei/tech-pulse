package com.techpulse.gateway.browser.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meilisearch.sdk.Client;
import com.meilisearch.sdk.Index;
import com.meilisearch.sdk.SearchRequest;
import com.meilisearch.sdk.model.Searchable;
import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.common.RequestContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.ahocorasick.trie.Trie;
import org.junit.jupiter.api.Test;

class MeiliAcExtractionStrategyTest {

    @Test
    void bodyUsesStricterTrieWhileTitleUsesPermissiveTrie() throws Exception {
        Client client = mock(Client.class);
        Index index = mock(Index.class);
        Searchable searchable = mock(Searchable.class);
        when(client.index("technologies")).thenReturn(index);
        when(index.search(any(SearchRequest.class))).thenReturn(searchable);
        when(searchable.getHits()).thenReturn(new ArrayList<>());

        AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
        when(dictionary.bodyTrie())
                .thenReturn(Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps().build());
        when(dictionary.titleHeadingTrie())
                .thenReturn(
                        Trie.builder()
                                .ignoreCase()
                                .onlyWholeWords()
                                .ignoreOverlaps()
                                .addKeyword("cloud")
                                .build());
        when(dictionary.patternToEntityId()).thenReturn(Map.of("cloud", "aws_cloud_services"));

        MeiliAcExtractionStrategy strategy =
                new MeiliAcExtractionStrategy(properties(), dictionary, client);

        assertThat(strategy.extract(bodyOnlySnapshot("cloud"), RequestContext.getDefaultInstance()))
                .isEmpty();
        assertThat(strategy.extract(titleSnapshot("cloud"), RequestContext.getDefaultInstance()))
                .extracting(candidate -> candidate.entityId())
                .containsExactly("aws_cloud_services");
    }

    private static BrowserFacadeProperties properties() {
        return new BrowserFacadeProperties(
                40_000,
                5_000,
                50,
                100,
                100,
                6,
                8,
                6,
                4,
                5,
                60,
                4_000,
                "meili_ac",
                "http://meilisearch:7700",
                "",
                "technologies",
                500,
                10,
                3600,
                3,
                true,
                false,
                "",
                "",
                false,
                1.5d,
                false);
    }

    private static BrowserAnnotateRequest.PageSnapshot bodyOnlySnapshot(String alias) {
        return new BrowserAnnotateRequest.PageSnapshot(
                "https://example.com/body",
                "https://example.com/body",
                "example.com",
                "General article",
                "This body mentions " + alias + " but has no title anchor.",
                List.of(),
                List.of(),
                "",
                "hash-body",
                null);
    }

    private static BrowserAnnotateRequest.PageSnapshot titleSnapshot(String alias) {
        return new BrowserAnnotateRequest.PageSnapshot(
                "https://example.com/title",
                "https://example.com/title",
                "example.com",
                alias + " migration guide",
                "Body text without extra anchors.",
                List.of(new BrowserAnnotateRequest.PageHeading(1, alias + " heading")),
                List.of(),
                "",
                "hash-title",
                null);
    }
}
