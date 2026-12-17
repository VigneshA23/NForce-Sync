package com.nforceone.sync.ai.knowledge;

import com.nforceone.sync.ai.contract.KnowledgeDocument;
import com.nforceone.sync.ai.navigation.PageRegistry;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The real bundled knowledge must (1) pass the schema validator against the real page registry and (2) only use audience tokens the
 * database accepts. ai_knowledge_chunk_audience has a CHECK constraint (V107): a unit tagged with any other capability makes the
 * whole reindex roll back and the index silently stays old (SYNC-832: MANAGES_PROJECT did exactly that). Widening the set needs a migration.
 */
class KnowledgeBundleAudienceTest {

    /** Keep in step with chk_ai_knowledge_chunk_audience (V107). */
    private static final Set<String> DB_ALLOWED = Set.of("EMPLOYEE", "PM", "ADMIN", "SUPERADMIN", "LEADS_PROJECT");

    @Test
    void realBundleValidatesAndUsesOnlyAudiencesTheDatabaseAccepts() {
        PageRegistry registry = new PageRegistry();
        registry.load();
        List<KnowledgeDocument> docs = new YamlKnowledgeSource().load();
        new KnowledgeSchemaValidator(registry).validate(docs);

        Set<String> used = new HashSet<>();
        docs.forEach(d -> {
            d.audience().forEach(r -> used.add(r.name()));
            used.addAll(d.capabilities());
        });
        used.removeAll(DB_ALLOWED);
        assertTrue(used.isEmpty(), "knowledge uses audience tokens the database CHECK constraint rejects: " + used);
    }
}
