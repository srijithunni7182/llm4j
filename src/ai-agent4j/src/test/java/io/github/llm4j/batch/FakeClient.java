package io.github.llm4j.batch;

import io.github.llm4j.LLMClient;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Stream;

/** A client whose calls answer from a function and which may expose a batch provider. */
final class FakeClient implements LLMClient {

    private final BatchProvider batches;
    private final Function<LLMRequest, LLMResponse> answer;
    final List<LLMRequest> calls = new CopyOnWriteArrayList<>();

    FakeClient(BatchProvider batches) {
        this(batches, r -> LLMResponse.builder().content("call " + text(r)).build());
    }

    FakeClient(BatchProvider batches, Function<LLMRequest, LLMResponse> answer) {
        this.batches = batches;
        this.answer = answer;
    }

    static String text(LLMRequest request) {
        return request.getMessages().get(request.getMessages().size() - 1).getContent();
    }

    @Override
    public LLMResponse chat(LLMRequest request) {
        calls.add(request);
        return answer.apply(request);
    }

    @Override
    public Stream<LLMResponse> chatStream(LLMRequest request) {
        return Stream.of(chat(request));
    }

    @Override
    public Optional<BatchProvider> batchProvider() {
        return Optional.ofNullable(batches);
    }

    static ChatItem item(String id, String model) {
        return new ChatItem(
                id, LLMRequest.builder().model(model).addUserMessage("text " + id).build());
    }
}
