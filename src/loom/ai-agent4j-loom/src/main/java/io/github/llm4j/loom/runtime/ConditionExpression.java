package io.github.llm4j.loom.runtime;

import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.lexer.Token;
import io.github.llm4j.loom.lexer.TokenType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A condition of {@code alt}, {@code loop until} or {@code rewind when}, parsed: comparisons,
 * {@code contains}, {@code in [...]}, {@code size(...)}, {@code is ok}, true/false variables, joined
 * with {@code and}, {@code or}, {@code not} and brackets.
 *
 * <p>Grammar, from loosest to tightest: {@code or} &gt; {@code and} &gt; {@code not} &gt; one test.
 *
 * <pre>
 * condition := and ('or' and)*
 * and       := unary ('and' unary)*
 * unary     := 'not' unary | '(' condition ')' | test
 * test      := path 'is' ['not'] 'ok'
 *            | operand (('==' | '!=' | '&lt;' | '&lt;=' | '&gt;' | '&gt;=') operand)?
 *            | operand 'contains' operand
 *            | operand 'in' '[' operand (',' operand)* ']'
 * operand   := path | '{' path '}' | "text" | number | size '(' path ')'
 * </pre>
 *
 * <p>On the right of a comparison a bare word is a word, as it always was ({@code kind == BILLING});
 * a variable is written {@code {name}}. A bare word that is also a variable's name is the mistake
 * {@code weave check} reports, because it reads like a variable and is compared as text.
 *
 * <p>Anything else (arithmetic, an unknown function, words left over) is a load error. A condition
 * never silently means something other than what is written.
 */
public final class ConditionExpression {

    private ConditionExpression() {}

    /** A condition that could not be read; the message says what to write. */
    public static final class Invalid extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final transient Token token;

        Invalid(Token token, String message) {
            super(message);
            this.token = token;
        }

        /** Where it went wrong, or null at the end of the condition. */
        public Token token() {
            return token;
        }
    }

    /** A parsed condition. */
    public sealed interface Expr permits Or, And, Not, Compare, Contains, In, IsOk, Flag {}

    /** True when any part is true. */
    public record Or(List<Expr> parts) implements Expr {}

    /** True when every part is true. */
    public record And(List<Expr> parts) implements Expr {}

    /** True when its part is false. */
    public record Not(Expr part) implements Expr {}

    /** {@code left op right}. */
    public record Compare(Operand left, String op, Operand right) implements Expr {}

    /** {@code left contains right}: a text holds a text, a list holds an item, a map holds a key. */
    public record Contains(Operand left, Operand right) implements Expr {}

    /** {@code left in [a, b]}: equal to one of the items. */
    public record In(Operand left, List<Operand> items) implements Expr {}

    /** {@code path is ok} or {@code path is not ok}. */
    public record IsOk(String path, boolean negated) implements Expr {}

    /** A variable that is the text {@code true}. */
    public record Flag(String path) implements Expr {}

    /** A value in a test. */
    public sealed interface Operand permits Path, Var, Text, Num, Word, Size {}

    /** A variable or {@code name.field} path, written bare on the left. */
    public record Path(String path) implements Operand {}

    /** A variable written {@code {name}}: on either side, always the variable. */
    public record Var(String path) implements Operand {}

    /** A quoted text. */
    public record Text(String text) implements Operand {}

    /** A number, as written. */
    public record Num(String text) implements Operand {}

    /** A bare word on the right: a text, as it always was ({@code kind == BILLING}). */
    public record Word(String word) implements Operand {}

    /** {@code size(path)}: the length of a list, map or text; 0 when unset. */
    public record Size(String path) implements Operand {}

    private static final Set<String> COMPARE = Set.of("==", "!=", "<", "<=", ">", ">=");
    private static final Set<String> RESERVED = Set.of("and", "or", "not", "contains", "in", "is");
    private static final Set<TokenType> ARITHMETIC = Set.of(TokenType.PLUS);

    // -----------------------------------------------------------------------------------------
    // Reading
    // -----------------------------------------------------------------------------------------

    /** Parses the tokens of a condition (without its outer brackets). */
    public static Expr parse(List<Token> tokens) {
        Objects.requireNonNull(tokens, "tokens");
        Reader r = new Reader(tokens);
        if (r.atEnd()) throw new Invalid(null, "the condition is empty: write a test such as (score < 7)");
        Expr e = r.or();
        if (!r.atEnd()) {
            Token t = r.peek();
            throw new Invalid(t, leftover(t));
        }
        return e;
    }

    /** Parses a condition's canonical text ({@link #canonical}), as kept in a script's tree. */
    public static Expr parseText(String text) {
        List<Token> tokens = new ArrayList<>(new Lexer(text).tokenize());
        tokens.removeIf(t -> t.getType() == TokenType.EOF);
        return parse(tokens);
    }

    private static String leftover(Token t) {
        if (ARITHMETIC.contains(t.getType()))
            return "a condition can't do arithmetic (\""
                    + t.getValue()
                    + "\"): work the number out in a step before it, or compare with a number";
        return "\""
                + t.getValue()
                + "\" is left over in this condition: join tests with and, or, not and brackets, such as (score < 7 and verdict == \"OK\")";
    }

    private static final class Reader {
        private final List<Token> tokens;
        private int i;

        Reader(List<Token> tokens) {
            this.tokens = tokens;
        }

        boolean atEnd() {
            return i >= tokens.size();
        }

        Token peek() {
            return tokens.get(i);
        }

        boolean word(String w) {
            return !atEnd() && peek().getType() == TokenType.IDENTIFIER && peek().getValue().equals(w);
        }

        boolean type(TokenType t) {
            return !atEnd() && peek().getType() == t;
        }

        Token next(String expected) {
            if (atEnd()) throw new Invalid(null, "the condition ends too soon: " + expected);
            return tokens.get(i++);
        }

        Expr or() {
            List<Expr> parts = new ArrayList<>(List.of(and()));
            while (word("or")) {
                i++;
                parts.add(and());
            }
            return parts.size() == 1 ? parts.get(0) : new Or(List.copyOf(parts));
        }

        Expr and() {
            List<Expr> parts = new ArrayList<>(List.of(unary()));
            while (word("and")) {
                i++;
                parts.add(unary());
            }
            return parts.size() == 1 ? parts.get(0) : new And(List.copyOf(parts));
        }

        Expr unary() {
            if (word("not")) {
                i++;
                return new Not(unary());
            }
            if (type(TokenType.LPAREN)) {
                i++;
                Expr inner = or();
                if (!type(TokenType.RPAREN))
                    throw new Invalid(atEnd() ? null : peek(), "a bracket is not closed: add ')'");
                i++;
                return inner;
            }
            return test();
        }

        Expr test() {
            Operand left = operand(true);
            if (word("is") && left instanceof Path p) {
                i++;
                boolean negated = false;
                if (word("not")) {
                    i++;
                    negated = true;
                }
                if (!word("ok")) throw new Invalid(atEnd() ? null : peek(), "write " + p.path() + " is ok, or " + p.path() + " is not ok");
                i++;
                return new IsOk(p.path(), negated);
            }
            if (word("contains")) {
                i++;
                return new Contains(left, operand(false));
            }
            if (word("in")) {
                i++;
                if (!type(TokenType.LBRACKET)) throw new Invalid(atEnd() ? null : peek(), "write the choices in square brackets: x in [\"a\", \"b\"]");
                i++;
                List<Operand> items = new ArrayList<>();
                do {
                    items.add(operand(false));
                    if (!type(TokenType.COMMA)) break;
                    i++;
                } while (true);
                if (!type(TokenType.RBRACKET)) throw new Invalid(atEnd() ? null : peek(), "close the choices with ']'");
                i++;
                return new In(left, List.copyOf(items));
            }
            if (!atEnd() && COMPARE.contains(peek().getValue()) && isOperator(peek())) {
                String op = tokens.get(i++).getValue();
                return new Compare(left, op, operand(false));
            }
            if (left instanceof Path p) return new Flag(p.path());
            if (left instanceof Var v) return new Flag(v.path());
            throw new Invalid(tokens.get(i - 1), "a text or a number alone is not a test: compare it, such as (verdict == \"OK\")");
        }

        Operand operand(boolean leftSide) {
            Token t = next(leftSide ? "write a test, such as (score < 7)" : "write what to compare with");
            // a keyword of the language (note, type, model, ...) is an ordinary name in a condition,
            // as it always was
            TokenType kind = isNameLike(t) ? TokenType.IDENTIFIER : t.getType();
            switch (kind) {
                case STRING_LITERAL:
                    return new Text(t.getValue());
                case NUMBER_LITERAL:
                    return new Num(t.getValue());
                case LBRACE: {
                    Token name = next("write a variable's name inside { }");
                    if (!isNameLike(name)) throw new Invalid(name, "write a variable's name inside { }, such as {limit}");
                    if (!type(TokenType.RBRACE)) throw new Invalid(atEnd() ? null : peek(), "close the variable with '}'");
                    i++;
                    return new Var(name.getValue());
                }
                case IDENTIFIER: {
                    String w = t.getValue();
                    if (w.equals("size") && type(TokenType.LPAREN)) {
                        i++;
                        Token name = next("write size(name)");
                        if (!isNameLike(name)) throw new Invalid(name, "write size(name), such as size(plan.tasks)");
                        if (!type(TokenType.RPAREN)) throw new Invalid(atEnd() ? null : peek(), "close size( with ')'");
                        i++;
                        return new Size(name.getValue());
                    }
                    if (type(TokenType.LPAREN))
                        throw new Invalid(t, "\"" + w + "(\" is not something a condition knows: the one function is size(name)");
                    if (RESERVED.contains(w)) throw new Invalid(t, "\"" + w + "\" needs something before it");
                    String path = w + keyed();
                    return leftSide ? new Path(path) : new Word(path);
                }
                default:
                    if (ARITHMETIC.contains(t.getType())) throw new Invalid(t, leftover(t));
                    throw new Invalid(t, "\"" + t.getValue() + "\" can't stand here in a condition");
            }
        }

        /** {@code [key]} after a name: one key of a keyed variable, as {@code -> out[key]} fills. */
        String keyed() {
            if (!type(TokenType.LBRACKET)) return "";
            int at = i;
            i++;
            if (!atEnd() && i + 1 < tokens.size() && tokens.get(i + 1).getType() == TokenType.RBRACKET) {
                String key = tokens.get(i).getValue();
                i += 2;
                return "[" + key + "]";
            }
            i = at;
            return "";
        }

        private static boolean isNameLike(Token t) {
            return t.getType() != TokenType.STRING_LITERAL
                    && t.getType() != TokenType.NUMBER_LITERAL
                    && t.getValue() != null
                    && t.getValue().matches("[A-Za-z_][A-Za-z0-9_.]*");
        }

        private static boolean isOperator(Token t) {
            return t.getType() != TokenType.STRING_LITERAL && t.getType() != TokenType.IDENTIFIER;
        }
    }

    // -----------------------------------------------------------------------------------------
    // Writing
    // -----------------------------------------------------------------------------------------

    /**
     * True for the conditions Loom has always had: one comparison of a path with a literal, one
     * true/false variable, or {@code is ok}. They keep the text they were always kept as, so graphs,
     * journals and recordings of existing scripts do not change.
     */
    public static boolean isSimple(Expr e) {
        if (e instanceof Flag || e instanceof IsOk) return true;
        return e instanceof Compare c
                && c.left() instanceof Path
                && (c.right() instanceof Text || c.right() instanceof Num || c.right() instanceof Word);
    }

    /**
     * The canonical text of a condition, in brackets, so it can never be mistaken for the text of
     * a simple one: spaced, words and texts in quotes, variables in braces.
     */
    public static String canonical(Expr e) {
        return "(" + write(e) + ")";
    }

    private static String write(Expr e) {
        if (e instanceof Or o)
            return o.parts().stream().map(p -> p instanceof And ? write(p) : bracket(p)).collect(Collectors.joining(" or "));
        if (e instanceof And a) return a.parts().stream().map(ConditionExpression::bracket).collect(Collectors.joining(" and "));
        if (e instanceof Not n) return "not " + bracket(n.part());
        if (e instanceof Compare c) return write(c.left()) + " " + c.op() + " " + write(c.right());
        if (e instanceof Contains c) return write(c.left()) + " contains " + write(c.right());
        if (e instanceof In in)
            return write(in.left()) + " in [" + in.items().stream().map(ConditionExpression::write).collect(Collectors.joining(", ")) + "]";
        if (e instanceof IsOk o) return o.path() + (o.negated() ? " is not ok" : " is ok");
        return ((Flag) e).path();
    }

    private static String bracket(Expr e) {
        return e instanceof Or || e instanceof And ? "(" + write(e) + ")" : write(e);
    }

    private static String write(Operand o) {
        if (o instanceof Path p) return p.path();
        if (o instanceof Var v) return "{" + v.path() + "}";
        if (o instanceof Text t) return quote(t.text());
        if (o instanceof Num n) return n.text();
        // bare, so it is read back as a word: `missing` keeps its meaning when the text is parsed again
        if (o instanceof Word w) return w.word();
        return "size(" + ((Size) o).path() + ")";
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** The variable paths a condition reads, in order, each once. */
    public static List<String> paths(Expr e) {
        List<String> out = new ArrayList<>();
        collect(e, out);
        return out.stream().distinct().toList();
    }

    private static void collect(Expr e, List<String> out) {
        if (e instanceof Or o) o.parts().forEach(p -> collect(p, out));
        else if (e instanceof And a) a.parts().forEach(p -> collect(p, out));
        else if (e instanceof Not n) collect(n.part(), out);
        else if (e instanceof Compare c) {
            collect(c.left(), out);
            collect(c.right(), out);
        } else if (e instanceof Contains c) {
            collect(c.left(), out);
            collect(c.right(), out);
        } else if (e instanceof In in) {
            collect(in.left(), out);
            in.items().forEach(x -> collect(x, out));
        } else if (e instanceof IsOk o) out.add(o.path());
        else if (e instanceof Flag f) out.add(f.path());
    }

    private static void collect(Operand o, List<String> out) {
        if (o instanceof Path p) out.add(p.path());
        else if (o instanceof Var v) out.add(v.path());
        else if (o instanceof Size z) out.add(z.path());
    }

    /**
     * The bare words written where a value goes ({@code kind == BILLING}): texts, which {@code weave
     * check} compares with the names of variables in scope.
     */
    public static List<String> bareWords(Expr e) {
        List<String> out = new ArrayList<>();
        words(e, out);
        return out.stream().distinct().toList();
    }

    private static void words(Expr e, List<String> out) {
        if (e instanceof Or o) o.parts().forEach(p -> words(p, out));
        else if (e instanceof And a) a.parts().forEach(p -> words(p, out));
        else if (e instanceof Not n) words(n.part(), out);
        else if (e instanceof Compare c) word(c.right(), out);
        else if (e instanceof Contains c) word(c.right(), out);
        else if (e instanceof In in) in.items().forEach(x -> word(x, out));
    }

    private static void word(Operand o, List<String> out) {
        if (o instanceof Word w && !w.word().equals("missing") && !w.word().equals("true") && !w.word().equals("false"))
            out.add(w.word());
    }

    // -----------------------------------------------------------------------------------------
    // Evaluating
    // -----------------------------------------------------------------------------------------

    /** Whether the condition holds against the run's variables. */
    public static boolean evaluate(Expr e, VariableContext context) {
        if (e instanceof Or o) return o.parts().stream().anyMatch(p -> evaluate(p, context));
        if (e instanceof And a) return a.parts().stream().allMatch(p -> evaluate(p, context));
        if (e instanceof Not n) return !evaluate(n.part(), context);
        if (e instanceof Compare c) return compare(c, context);
        if (e instanceof Contains c) return contains(value(c.left(), context), value(c.right(), context));
        if (e instanceof In in) return in.items().stream().anyMatch(item -> same(value(in.left(), context), value(item, context)));
        if (e instanceof IsOk o) return o.negated() != ConditionEvaluator.ok(o.path(), context);
        return "true".equalsIgnoreCase(text(ConditionEvaluator.resolvePath(((Flag) e).path(), context)));
    }

    private static boolean compare(Compare c, VariableContext context) {
        Object left = value(c.left(), context);
        // `missing` is the value of an optional field the text did not state (docs/specs/24, R4)
        if (c.right() instanceof Word w && w.word().equals("missing") && left == null) {
            if (c.op().equals("==")) return true;
            if (c.op().equals("!=")) return false;
        }
        String a = text(left);
        String b = text(value(c.right(), context));
        if (ConditionEvaluator.isNumeric(a) && ConditionEvaluator.isNumeric(b)) {
            int cmp = Double.compare(Double.parseDouble(a), Double.parseDouble(b));
            return switch (c.op()) {
                case "==" -> cmp == 0;
                case "!=" -> cmp != 0;
                case "<" -> cmp < 0;
                case "<=" -> cmp <= 0;
                case ">" -> cmp > 0;
                case ">=" -> cmp >= 0;
                default -> false;
            };
        }
        return switch (c.op()) {
            case "==" -> a.equals(b);
            case "!=" -> !a.equals(b);
            default -> false;
        };
    }

    private static boolean contains(Object haystack, Object needle) {
        if (haystack == null || needle == null) return false;
        String n = text(needle);
        if (haystack instanceof Collection<?> list) return list.stream().anyMatch(item -> same(item, needle));
        if (haystack instanceof Map<?, ?> map) return map.keySet().stream().anyMatch(k -> text(k).equals(n));
        return text(haystack).contains(n);
    }

    private static boolean same(Object a, Object b) {
        String x = text(a);
        String y = text(b);
        if (ConditionEvaluator.isNumeric(x) && ConditionEvaluator.isNumeric(y))
            return Double.compare(Double.parseDouble(x), Double.parseDouble(y)) == 0;
        return x.equals(y);
    }

    private static Object value(Operand o, VariableContext context) {
        if (o instanceof Path p) return ConditionEvaluator.resolvePath(p.path(), context);
        if (o instanceof Var v) return ConditionEvaluator.resolvePath(v.path(), context);
        if (o instanceof Text t) return t.text();
        if (o instanceof Num n) return n.text();
        if (o instanceof Word w) return w.word();
        return size(ConditionEvaluator.resolvePath(((Size) o).path(), context));
    }

    private static long size(Object o) {
        if (o == null) return 0;
        if (o instanceof Collection<?> c) return c.size();
        if (o instanceof Map<?, ?> m) return m.size();
        return o.toString().length();
    }

    private static String text(Object o) {
        if (o == null) return "";
        if (o instanceof Double d && d == Math.rint(d) && !d.isInfinite()) return String.valueOf(d.longValue());
        return o.toString();
    }

    /** A condition as a person reads it: the canonical text without its outer brackets. */
    static String display(Expr e) {
        return write(e);
    }
}
