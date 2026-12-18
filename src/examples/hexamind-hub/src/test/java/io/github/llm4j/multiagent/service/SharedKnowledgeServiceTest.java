package io.github.llm4j.multiagent.service;

import io.github.llm4j.agent.knowledge.model.Entity;
import io.github.llm4j.agent.knowledge.model.Relation;
import io.github.llm4j.agent.knowledge.model.Triple;
import io.github.llm4j.agent.rag.embedding.EmbeddingProvider;
import io.github.llm4j.multiagent.persistence.repository.KnowledgeRepository;
import io.github.llm4j.multiagent.persistence.repository.KnowledgeTripleRepository;
import io.github.llm4j.multiagent.persistence.repository.VectorEntryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/** Stats and concepts read from the live in-memory stores and from what was archived. */
class SharedKnowledgeServiceTest {

    private KnowledgeTripleRepository triples;
    private VectorEntryRepository vectors;
    private SharedKnowledgeService service;

    @BeforeEach
    void setUp() {
        triples = mock(KnowledgeTripleRepository.class);
        vectors = mock(VectorEntryRepository.class);
        service = new SharedKnowledgeService(mock(KnowledgeRepository.class), triples, vectors,
                mock(EmbeddingProvider.class));
    }

    private void addTriple(String sessionId, String subject, String object) {
        Entity s = Entity.builder().id(subject).type("Concept").build();
        Entity o = Entity.builder().id(object).type("Concept").build();
        service.getKnowledgeGraph(sessionId).addTriple(new Triple(s, Relation.builder().type("RELATES_TO").build(), o));
    }

    @Test
    void statsComeFromMemoryWhileTheSessionIsActive() {
        addTriple("s1", "cache", "latency");
        service.getVectorStore("s1").add("v1", new float[] {1f, 0f}, Map.of());
        service.getVectorStore("s1").add("v2", new float[] {0f, 1f}, Map.of());

        SharedKnowledgeService.KnowledgeStats stats = service.getKnowledgeStats("s1");

        assertThat(stats.getVectorCount()).isEqualTo(2);
        assertThat(stats.getTripleCount()).isEqualTo(1);
        verifyNoInteractions(triples, vectors);
    }

    @Test
    void statsFallBackToTheArchiveForAnInactiveSession() {
        when(vectors.findBySessionId("old")).thenReturn(List.of());
        when(triples.findBySessionId("old")).thenReturn(List.of());

        SharedKnowledgeService.KnowledgeStats stats = service.getKnowledgeStats("old");

        assertThat(stats.getVectorCount()).isZero();
        assertThat(stats.getTripleCount()).isZero();
        verify(vectors).findBySessionId("old");
        verify(triples).findBySessionId("old");
    }

    @Test
    void globalConceptsMergeTheArchiveWithActiveSessionsWithoutDuplicates() {
        when(triples.findTopConcepts(any())).thenReturn(new ArrayList<>(List.of("cache", "queues")));
        addTriple("s1", "cache", "latency");
        addTriple("s2", "sharding", "latency");

        assertThat(service.getGlobalConcepts()).containsExactlyInAnyOrder("cache", "queues", "sharding");
    }

    @Test
    void aggregatedStatsAreZeroWithoutSessions() {
        assertThat(service.getAggregatedStats(null).getTripleCount()).isZero();
        assertThat(service.getAggregatedStats(List.of()).getVectorCount()).isZero();
        verifyNoInteractions(triples, vectors);
    }

    @Test
    void aggregatedStatsAddActiveSessionsToTheArchiveAndSkipOthers() {
        when(triples.countBySessionIdIn(anyList())).thenReturn(3);
        when(vectors.countBySessionIdIn(anyList())).thenReturn(4);
        addTriple("mine", "cache", "latency");
        service.getVectorStore("mine").add("v1", new float[] {1f}, Map.of());
        addTriple("someone-else", "sharding", "latency");
        service.getVectorStore("someone-else").add("v2", new float[] {1f}, Map.of());

        SharedKnowledgeService.KnowledgeStats stats = service.getAggregatedStats(List.of("mine", "archived"));

        assertThat(stats.getTripleCount()).isEqualTo(4);
        assertThat(stats.getVectorCount()).isEqualTo(5);
    }

    @Test
    void archivingAnUnknownSessionWritesNothing() {
        service.archiveSession("never-started");

        verifyNoInteractions(triples, vectors);
    }

    @Test
    void loadingAnActiveSessionDoesNotReadTheArchive() {
        service.getVectorStore("s1");

        service.loadSession("s1");

        verifyNoInteractions(triples, vectors);
    }

    @Test
    void loadingASessionWithNothingArchivedLeavesItEmpty() {
        when(vectors.findBySessionId("empty")).thenReturn(List.of());
        when(triples.findBySessionId("empty")).thenReturn(List.of());

        service.loadSession("empty");

        assertThat(service.getKnowledgeGraph("empty").getTripleCount()).isZero();
    }
}
