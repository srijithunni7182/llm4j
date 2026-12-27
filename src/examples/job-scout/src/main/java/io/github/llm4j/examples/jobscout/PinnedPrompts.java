package io.github.llm4j.examples.jobscout;

import io.github.llm4j.agent.prompt.MarkdownFolderPromptRegistry;
import io.github.llm4j.agent.prompt.PromptRegistry;
import io.github.llm4j.agent.prompt.PromptTemplate;
import java.nio.file.Path;
import java.util.Optional;

/**
 * The prompt folder, with every prompt held at one version when it has it (a prompt with no such version uses its
 * latest). Moving from v1 to v2 is how the example "writes down" the rules the ledger uncovered; Loom sees a different
 * agent and starts a new record for it.
 */
final class PinnedPrompts implements PromptRegistry {

    private final MarkdownFolderPromptRegistry folder;
    private final String version;

    PinnedPrompts(Path folder, String version) {
        this.folder = new MarkdownFolderPromptRegistry(folder);
        this.version = version;
    }

    @Override
    public Optional<PromptTemplate> get(String id) {
        Optional<PromptTemplate> pinned = folder.get(id, version);
        return pinned.isPresent() ? pinned : folder.get(id);
    }

    @Override
    public Optional<PromptTemplate> get(String id, String v) {
        return folder.get(id, v);
    }

    @Override
    public void reload() {
        folder.reload();
    }
}
