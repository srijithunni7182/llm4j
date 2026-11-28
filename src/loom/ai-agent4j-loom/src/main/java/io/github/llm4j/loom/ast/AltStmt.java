package io.github.llm4j.loom.ast;

import java.util.ArrayList;
import java.util.List;

public class AltStmt extends LocatedStatement {
    private final String condition;
    private final List<Statement> ifBranch = new ArrayList<>();
    private final List<Statement> elseBranch = new ArrayList<>();

    public AltStmt(String condition) {
        this.condition = condition;
    }

    public String getCondition() {
        return condition;
    }

    private java.util.List<String> conditionWords = java.util.List.of();

    /**
     * The bare words written where a value goes in the condition ({@code kind == BILLING}): texts,
     * which {@code weave check} compares with the names of variables in scope.
     */
    public java.util.List<String> getConditionWords() {
        return conditionWords;
    }

    /** Sets the bare words of the condition, as the parser read them. */
    public void setConditionWords(java.util.List<String> words) {
        this.conditionWords = java.util.List.copyOf(words);
    }

    public List<Statement> getIfBranch() {
        return ifBranch;
    }

    public List<Statement> getElseBranch() {
        return elseBranch;
    }

    public void addIfStatement(Statement stmt) {
        this.ifBranch.add(stmt);
    }

    public void addElseStatement(Statement stmt) {
        this.elseBranch.add(stmt);
    }
}
