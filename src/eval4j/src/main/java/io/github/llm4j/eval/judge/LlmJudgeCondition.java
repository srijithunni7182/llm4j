package io.github.llm4j.eval.judge;

import io.github.llm4j.LLMClient;
import io.github.llm4j.agent.AgentResult;
import io.github.llm4j.classify.Classifier;
import io.github.llm4j.eval.export.JudgeTelemetry;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import org.assertj.core.api.Condition;
import org.assertj.core.description.Description;
import org.assertj.core.description.TextDescription;

/**
 * An AssertJ {@link Condition} that asks an LLM to grade something against a natural-language
 * criterion, rather than checking it deterministically. Build one with {@link #llmJudged(String)}
 * and use it anywhere AssertJ accepts a {@code Condition}, e.g. {@code
 * assertThat(result).is(llmJudged("Correctness").criteria(...).judge(judgeClient).threshold(0.7))}.
 *
 * <p>This condition is deliberately typed as {@code Condition<Object>} rather than {@code
 * Condition<AgentResult>}: AssertJ's {@code is(Condition<? super ACTUAL>)} accepts it against any
 * actual type as a result, so the same condition works against an {@link AgentResult}, a raw {@link
 * LLMResponse}, or a plain {@link String} without forcing a generic type witness at every call
 * site. {@link #matches(Object)} resolves which of those it received.
 *
 * <p>By default this makes one judge call at temperature 0 (deterministic). Setting {@link
 * Builder#samples(int)} above 1 switches to temperature {@value #MULTI_SAMPLE_TEMPERATURE} and
 * averages that many independent judge calls (self-consistency), trading judge-call cost for a less
 * noise-sensitive score. Setting {@link Builder#cache(JudgeCache)} avoids repeating identical judge
 * calls — each of the {@code samples} draws is cached under its own key, so a rerun with an
 * unchanged input replays the same draws instead of re-spending judge calls, while a genuinely new
 * input still gets fresh ones.
 *
 * <p><b>Thread-safety of a shared/reused instance:</b> the failure-message description is stored
 * per-thread, so the same built condition can safely be reused across parallel-running tests
 * without one test's failure message showing another's score/reason. It is not, however, safe to
 * call {@link #matches(Object)} concurrently from the *same* thread expecting independent verdicts
 * — one thread only ever sees its own most recent call.
 */
public final class LlmJudgeCondition extends Condition<Object> {

    /** Temperature used when {@code samples == 1}, favoring a single reproducible judge call. */
    static final double SINGLE_SAMPLE_TEMPERATURE = 0.0;

    /**
     * Temperature used when {@code samples > 1}: self-consistency only reduces noise if the sampled
     * judge calls can actually disagree with each other, which a temperature-0 judge call mostly
     * won't.
     */
    static final double MULTI_SAMPLE_TEMPERATURE = 0.7;

    private final String name;
    private final String criteria;
    private final LLMClient judge;
    private final Classifier classifier;
    private final boolean graded;
    private final double threshold;
    private final String input;
    private final String expectedOutput;
    private final List<String> context;
    private final List<String> retrievalContext;
    private final JudgeCache cache;
    private final int samples;
    private final boolean includeTrajectory;
    private final String judgeIdentifier;
    private final List<String> dimensions;

    /**
     * Per-thread override of the failure description, so a shared/reused condition instance is safe
     * under parallel test execution — see the class Javadoc.
     */
    private final ThreadLocal<Description> perThreadDescription = new ThreadLocal<>();

    private LlmJudgeCondition(Builder builder) {
        super("llm-judged \"" + builder.name + "\" (threshold=" + builder.threshold + ")");
        this.name = builder.name;
        this.criteria = Objects.requireNonNull(builder.criteria, "criteria cannot be null");
        if (builder.judge != null && builder.classifier != null) {
            throw new IllegalStateException(
                    "set either judge(LLMClient) or classifier(Classifier) on \""
                            + builder.name
                            + "\", not both");
        }
        this.classifier = builder.classifier;
        this.graded = builder.graded;
        this.judge =
                builder.classifier != null
                        ? null
                        : Objects.requireNonNull(builder.judge, "judge cannot be null");
        this.threshold = builder.threshold;
        this.input = builder.input;
        this.expectedOutput = builder.expectedOutput;
        this.context = builder.context;
        this.retrievalContext = builder.retrievalContext;
        this.cache = builder.cache;
        this.samples = builder.samples;
        this.includeTrajectory = builder.includeTrajectory;
        this.judgeIdentifier = builder.judgeIdentifier;
        this.dimensions = builder.dimensions;
    }

    @Override
    public Description description() {
        Description perThread = perThreadDescription.get();
        return perThread != null ? perThread : super.description();
    }

    @Override
    public boolean matches(Object actual) {
        long startedNanos = System.nanoTime();
        JudgeVerdict combined = evaluate(actual);
        long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000;
        perThreadDescription.set(
                new TextDescription(
                        "%s",
                        String.format(
                                java.util.Locale.ROOT,
                                "llm-judged \"%s\" (score=%.2f, threshold=%.2f)%s",
                                name,
                                combined.score(),
                                threshold,
                                classifier != null && combined.reason().isBlank()
                                        ? ""
                                        : ": " + combined.reason())));
        io.github.llm4j.eval.report.EvalDetails details =
                new io.github.llm4j.eval.report.EvalDetails(
                        input,
                        OutputExtractor.extract(actual),
                        expectedOutput,
                        retrievalContext,
                        elapsedMs);
        if (dimensions.isEmpty()) {
            io.github.llm4j.eval.report.EvalRecorder.record(
                    name, combined.score(), threshold, combined.reason(), judgeIdentifier, details);
        } else {
            // one judge call, filed under every dimension it speaks to
            io.github.llm4j.eval.export.MetricRef base =
                    io.github.llm4j.eval.export.MetricRef.of(name);
            for (String dimension : dimensions) {
                io.github.llm4j.eval.export.MetricRef ref =
                        new io.github.llm4j.eval.export.MetricRef(
                                base.id()
                                        + "-"
                                        + io.github.llm4j.eval.export.MetricRef.slug(dimension),
                                base.name(),
                                base.kind(),
                                base.family(),
                                base.facet(),
                                dimension,
                                null,
                                null,
                                null);
                io.github.llm4j.eval.report.EvalRecorder.record(
                        ref,
                        combined.score(),
                        threshold,
                        combined.reason(),
                        judgeIdentifier,
                        details);
            }
        }
        return combined.score() >= threshold;
    }

    /**
     * Runs the judge (honouring {@code samples} and {@code cache}) and returns the combined verdict
     * without asserting. Use this outside tests, e.g. as a runtime quality gate that reports
     * scores.
     *
     * @param actual an {@code AgentResult}, {@code LLMResponse}, or {@code String} to judge
     * @return the (averaged, if sampled) verdict
     */
    public JudgeVerdict evaluate(Object actual) {
        String actualOutput = OutputExtractor.extract(actual);
        String trajectory = includeTrajectory ? OutputExtractor.extractTrajectory(actual) : null;
        double temperature = samples > 1 ? MULTI_SAMPLE_TEMPERATURE : SINGLE_SAMPLE_TEMPERATURE;
        String baseKey = cache != null ? cacheKey(actualOutput, trajectory, temperature) : null;

        List<JudgeVerdict> verdicts = new ArrayList<>(samples);
        for (int i = 0; i < samples; i++) {
            String sampleKey = baseKey != null ? baseKey + "#" + i : null;
            JudgeVerdict verdict = sampleKey != null ? cache.get(sampleKey).orElse(null) : null;
            if (verdict != null) {
                JudgeTelemetry.cacheHit(telemetryId());
            }
            if (verdict == null) {
                io.github.llm4j.eval.export.EvalRun.get()
                        .gate(io.github.llm4j.eval.export.MetricRef.of(name), telemetryId());
                verdict = callJudge(actualOutput, trajectory, temperature);
                if (sampleKey != null) {
                    cache.put(sampleKey, verdict);
                }
            }
            verdicts.add(verdict);
        }

        return combine(verdicts);
    }

    /**
     * One judgment of a batched evaluation: a condition and the output it judges.
     *
     * @param condition the judge, with its criterion and the case's input and expectation
     * @param actual an {@code AgentResult}, {@code LLMResponse}, or {@code String} to judge
     */
    public record Judgment(LlmJudgeCondition condition, Object actual) {
        /** Checks both parts. */
        public Judgment {
            Objects.requireNonNull(condition, "condition");
            Objects.requireNonNull(actual, "actual");
        }
    }

    /**
     * {@link #evaluate} for many judgments at once, with every judge call that is not already
     * cached sent as one batch through {@code batch} (R11), usually at the provider's batch price.
     * The batch's client answers, not each condition's own judge. A condition that judges with a
     * classifier is evaluated one call at a time, as {@link #evaluate} would.
     *
     * <p>Answers are cached as they are read (with a cache), so a run that fails part-way sends
     * only what is missing next time.
     *
     * @return one verdict per judgment, in order
     * @throws JudgeEvaluationException when a judge call failed or its answer could not be read;
     *     the verdicts that were read are cached all the same
     */
    public static List<JudgeVerdict> evaluateAll(
            List<Judgment> judgments, io.github.llm4j.eval.batch.JudgeBatch batch) {
        Objects.requireNonNull(judgments, "judgments");
        Objects.requireNonNull(batch, "batch");
        JudgeVerdict[][] verdicts = new JudgeVerdict[judgments.size()][];
        List<io.github.llm4j.batch.ChatItem> items = new ArrayList<>();
        List<int[]> slots = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (int j = 0; j < judgments.size(); j++) {
            LlmJudgeCondition c = judgments.get(j).condition();
            Object actual = judgments.get(j).actual();
            if (c.classifier != null) {
                verdicts[j] = new JudgeVerdict[] {c.evaluate(actual)};
                continue;
            }
            String output = OutputExtractor.extract(actual);
            String trajectory =
                    c.includeTrajectory ? OutputExtractor.extractTrajectory(actual) : null;
            double temperature =
                    c.samples > 1 ? MULTI_SAMPLE_TEMPERATURE : SINGLE_SAMPLE_TEMPERATURE;
            String baseKey = c.cache == null ? null : c.cacheKey(output, trajectory, temperature);
            verdicts[j] = new JudgeVerdict[c.samples];
            for (int i = 0; i < c.samples; i++) {
                String key = baseKey == null ? null : baseKey + "#" + i;
                JudgeVerdict hit = key == null ? null : c.cache.get(key).orElse(null);
                if (hit != null) {
                    JudgeTelemetry.cacheHit(c.telemetryId());
                    verdicts[j][i] = hit;
                    continue;
                }
                items.add(
                        new io.github.llm4j.batch.ChatItem(
                                "j" + j + "-" + i, c.request(output, trajectory, temperature)));
                slots.add(new int[] {j, i});
                keys.add(key);
            }
        }
        List<String> failures = new ArrayList<>();
        if (!items.isEmpty()) {
            List<io.github.llm4j.batch.BatchResult> results = batch.run(items);
            for (int n = 0; n < results.size(); n++) {
                int[] slot = slots.get(n);
                LlmJudgeCondition c = judgments.get(slot[0]).condition();
                try {
                    JudgeVerdict verdict = c.read(results.get(n));
                    verdicts[slot[0]][slot[1]] = verdict;
                    if (keys.get(n) != null) c.cache.put(keys.get(n), verdict);
                } catch (JudgeEvaluationException e) {
                    failures.add("judgment " + slot[0] + " (" + c.name + "): " + e.getMessage());
                }
            }
        }
        if (!failures.isEmpty()) {
            throw new JudgeEvaluationException(
                    failures.size()
                            + " batched judge call(s) failed: "
                            + String.join("; ", failures));
        }
        List<JudgeVerdict> combined = new ArrayList<>(judgments.size());
        for (int j = 0; j < judgments.size(); j++) {
            combined.add(judgments.get(j).condition().combine(List.of(verdicts[j])));
        }
        return combined;
    }

    private String cacheKey(String actualOutput, String trajectory, double temperature) {
        return JudgeCacheKey.compute(
                name,
                criteria,
                input,
                expectedOutput,
                context,
                retrievalContext,
                actualOutput,
                trajectory,
                temperature,
                cacheIdentifier());
    }

    private LLMRequest request(String actualOutput, String trajectory, double temperature) {
        String userMessage =
                JudgePrompt.buildUserMessage(
                        name,
                        criteria,
                        input,
                        expectedOutput,
                        context,
                        retrievalContext,
                        actualOutput,
                        trajectory);
        return LLMRequest.builder()
                .addSystemMessage(JudgePrompt.SYSTEM_PROMPT)
                .addUserMessage(userMessage)
                .temperature(temperature)
                .build();
    }

    private JudgeVerdict read(io.github.llm4j.batch.BatchResult result) {
        String id = telemetryId();
        if (result instanceof io.github.llm4j.batch.BatchResult.Succeeded ok) {
            LLMResponse.TokenUsage usage = ok.response().getTokenUsage();
            JudgeTelemetry.callMade(
                    id,
                    0,
                    usage == null ? 0 : usage.getPromptTokens(),
                    usage == null ? 0 : usage.getCompletionTokens(),
                    false);
            return JudgeResponseParser.parse(ok.response().getContent());
        }
        JudgeTelemetry.callMade(id, 0, 0, 0, true);
        String why =
                result instanceof io.github.llm4j.batch.BatchResult.Failed failed
                        ? failed.error().message()
                        : result.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
        throw new JudgeEvaluationException("the judge call was not answered: " + why);
    }

    /** The criterion name this condition was built with. */
    public String getName() {
        return name;
    }

    /** The pass threshold (0.0-1.0) this condition was built with. */
    public double getThreshold() {
        return threshold;
    }

    /**
     * The judge identifier folded into the cache key; a classifier's verdicts never share keys with
     * a chat judge's, nor graded with yes/no.
     */
    private String cacheIdentifier() {
        if (classifier == null) return judgeIdentifier;
        return (judgeIdentifier == null ? "" : judgeIdentifier)
                + "#classifier:"
                + (graded ? "graded" : "yesno");
    }

    private String telemetryId() {
        return io.github.llm4j.eval.export.MetricRef.slug(
                judgeIdentifier == null ? "judge" : judgeIdentifier);
    }

    private JudgeVerdict callClassifier(String actualOutput, String trajectory) {
        String id = telemetryId();
        long start = System.nanoTime();
        try {
            ClassifierJudge.Judged judged =
                    ClassifierJudge.judge(
                            classifier,
                            graded,
                            name,
                            criteria,
                            input,
                            expectedOutput,
                            context,
                            retrievalContext,
                            actualOutput,
                            trajectory);
            io.github.llm4j.classify.ClassifyUsage usage = judged.result().usage();
            JudgeTelemetry.callMade(
                    id,
                    (System.nanoTime() - start) / 1_000_000,
                    usage.inputTokens(),
                    usage.outputTokens(),
                    false);
            return judged.verdict();
        } catch (Exception e) {
            JudgeTelemetry.callMade(id, (System.nanoTime() - start) / 1_000_000, 0, 0, true);
            throw new JudgeEvaluationException(
                    "Judge call failed for criterion \"" + name + "\"", e);
        }
    }

    private JudgeVerdict callJudge(String actualOutput, String trajectory, double temperature) {
        if (classifier != null) return callClassifier(actualOutput, trajectory);
        LLMRequest request = request(actualOutput, trajectory, temperature);
        String id = telemetryId();
        long start = System.nanoTime();
        try {
            LLMResponse response = judge.chat(request);
            LLMResponse.TokenUsage usage = response.getTokenUsage();
            JudgeTelemetry.callMade(
                    id,
                    (System.nanoTime() - start) / 1_000_000,
                    usage == null ? 0 : usage.getPromptTokens(),
                    usage == null ? 0 : usage.getCompletionTokens(),
                    false);
            return JudgeResponseParser.parse(response.getContent());
        } catch (JudgeEvaluationException e) {
            JudgeTelemetry.callMade(id, (System.nanoTime() - start) / 1_000_000, 0, 0, true);
            throw e;
        } catch (Exception e) {
            JudgeTelemetry.callMade(id, (System.nanoTime() - start) / 1_000_000, 0, 0, true);
            throw new JudgeEvaluationException(
                    "Judge call failed for criterion \"" + name + "\"", e);
        }
    }

    private JudgeVerdict combine(List<JudgeVerdict> verdicts) {
        if (verdicts.size() == 1) {
            return verdicts.get(0);
        }
        double averageScore =
                verdicts.stream().mapToDouble(JudgeVerdict::score).average().orElseThrow();
        if (classifier != null && verdicts.stream().allMatch(v -> v.reason().isBlank())) {
            return new JudgeVerdict(averageScore, "");
        }
        String reasons =
                IntStream.range(0, verdicts.size())
                        .mapToObj(i -> "(" + (i + 1) + ") " + verdicts.get(i).reason())
                        .reduce((a, b) -> a + " " + b)
                        .orElse("");
        return new JudgeVerdict(
                averageScore, "Averaged over " + verdicts.size() + " samples. " + reasons);
    }

    public static Builder llmJudged(String name) {
        return new Builder(Objects.requireNonNull(name, "name cannot be null"));
    }

    public static final class Builder {
        private final String name;
        private String criteria;
        private LLMClient judge;
        private Classifier classifier;
        private boolean graded;
        private double threshold = 0.5;
        private String input;
        private String expectedOutput;
        private List<String> context;
        private List<String> retrievalContext;
        private JudgeCache cache;
        private int samples = 1;
        private boolean includeTrajectory;
        private String judgeIdentifier;
        private List<String> dimensions = List.of();

        private Builder(String name) {
            this.name = name;
        }

        public Builder criteria(String criteria) {
            this.criteria = criteria;
            return this;
        }

        public Builder judge(LLMClient judge) {
            this.judge = judge;
            return this;
        }

        /**
         * Judges with a {@link Classifier} instead of a chat model: the criterion becomes one
         * yes/no question (the score is the probability of yes), or one question on a five-point
         * scale with {@link #graded(boolean)}. A judgement is then one short call, and {@code
         * threshold}, {@code samples}, {@code cache}, telemetry and {@code dimensions} work as they
         * do with {@link #judge(LLMClient)}. Set one of the two, not both. The verdict has no
         * reason text unless the classifier gave a rationale ({@code
         * LlmClassifier.builder(..).withRationale(true)}).
         */
        public Builder classifier(Classifier classifier) {
            this.classifier = classifier;
            return this;
        }

        /**
         * With {@link #classifier(Classifier)}: grade the criterion on a five-point scale (the
         * score is the position) rather than ask yes/no. Default false.
         */
        public Builder graded(boolean graded) {
            this.graded = graded;
            return this;
        }

        public Builder threshold(double threshold) {
            this.threshold = threshold;
            return this;
        }

        public Builder input(String input) {
            this.input = input;
            return this;
        }

        public Builder expectedOutput(String expectedOutput) {
            this.expectedOutput = expectedOutput;
            return this;
        }

        public Builder context(List<String> context) {
            this.context =
                    context == null ? null : Collections.unmodifiableList(new ArrayList<>(context));
            return this;
        }

        public Builder retrievalContext(List<String> retrievalContext) {
            this.retrievalContext =
                    retrievalContext == null
                            ? null
                            : Collections.unmodifiableList(new ArrayList<>(retrievalContext));
            return this;
        }

        /**
         * Caches each judge call this condition makes, keyed by its exact content. Not applied by
         * default. See {@link InMemoryJudgeCache} (per-run) and {@link FileSystemJudgeCache}
         * (persists across runs, e.g. for CI).
         */
        public Builder cache(JudgeCache cache) {
            this.cache = cache;
            return this;
        }

        /**
         * Number of independent judge calls to average (self-consistency). Defaults to 1
         * (deterministic, temperature 0). Values above 1 switch to temperature {@value
         * LlmJudgeCondition#MULTI_SAMPLE_TEMPERATURE} so the samples can actually differ.
         */
        public Builder samples(int samples) {
            if (samples < 1) {
                throw new IllegalArgumentException("samples must be at least 1, got: " + samples);
            }
            this.samples = samples;
            return this;
        }

        /**
         * When {@code actual} is an {@link AgentResult}, includes the full step trajectory
         * (thought/action/input/outcome/observation per step) in the judge prompt, not just the
         * final answer. Off by default. Presets that need to judge the whole run (e.g. task
         * completion) turn this on; presets grading just the final answer's content (e.g.
         * correctness) should leave it off to avoid diluting the judge's focus.
         */
        public Builder includeTrajectory(boolean includeTrajectory) {
            this.includeTrajectory = includeTrajectory;
            return this;
        }

        /**
         * Optional free-form identifier for the judge model in use (e.g. {@code "gemini-2.5-pro"}),
         * folded into the {@link JudgeCache} key. {@code LLMClient} doesn't expose which model or
         * provider it wraps, so without this, switching judge models while reusing the same cache
         * would silently replay verdicts graded by the old model. Only matters when a cache is set.
         */
        public Builder judgeIdentifier(String judgeIdentifier) {
            this.judgeIdentifier = judgeIdentifier;
            return this;
        }

        /**
         * The quality dimensions this check speaks to (for example {@code "fact-checking"}). The
         * judge is called once; its verdict is recorded under each dimension, so the report's
         * dimension rings are filled from your checks. Without it the verdict is classified by the
         * metric's name.
         */
        public Builder dimensions(List<String> dimensions) {
            this.dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
            return this;
        }

        /** Shorthand for {@link #dimensions(List)} with one or more dimensions. */
        public Builder dimensions(String... dimensions) {
            return dimensions(dimensions == null ? null : List.of(dimensions));
        }

        /**
         * Binds the case being judged in one call: its input, expected output, retrieved context
         * and dimensions. Anything set explicitly afterwards wins.
         */
        public Builder scenario(io.github.llm4j.eval.dataset.EvalScenario scenario) {
            Objects.requireNonNull(scenario, "scenario cannot be null");
            this.input = scenario.input();
            this.expectedOutput = scenario.expectedOutput();
            if (scenario.retrievalContext() != null) {
                retrievalContext(scenario.retrievalContext());
            }
            return dimensions(scenario.dimensions());
        }

        public LlmJudgeCondition build() {
            return new LlmJudgeCondition(this);
        }
    }
}
