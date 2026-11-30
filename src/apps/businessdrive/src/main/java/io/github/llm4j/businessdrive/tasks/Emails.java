package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.businessdrive.Signer;
import io.github.llm4j.businessdrive.channels.Mailer;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What every marketing email carries, whatever a model wrote: who it is from, the sender's postal
 * address, why the reader gets it, and an unsubscribe link that works with one click (RFC 8058).
 */
final class Emails {

    /** The longest subject line taken. */
    static final int MAX_SUBJECT = 150;

    private Emails() {}

    /** A subject and a body, split from a writer's text: the first line is the subject. */
    record Draft(String subject, String body) {}

    /** Splits {@code text} into its subject (first line, without a {@code Subject:} label) and body. */
    static Draft split(String text) {
        String[] parts = text.strip().split("\n", 2);
        String subject = parts[0].replaceFirst("(?i)^subject:\\s*", "").strip();
        String body = parts.length > 1 ? parts[1].strip() : "";
        if (subject.isEmpty() || body.isEmpty()) throw new IllegalArgumentException("the email has no subject line followed by a body");
        if (subject.length() > MAX_SUBJECT) throw new IllegalArgumentException("the subject has " + subject.length() + " characters; at most " + MAX_SUBJECT);
        if (subject.contains("\r")) throw new IllegalArgumentException("the subject holds a line break");
        return new Draft(subject, body);
    }

    /** The unsubscribe address for {@code email} in {@code w}. */
    static String unsubscribeUrl(Workspace w, Signer signer, String email) {
        return w.publicBaseUrl().replaceAll("/+$", "") + "/u/" + w.id() + "/" + signer.token(w.id(), email);
    }

    /** The mail to {@code to}: the body, the footer, and the one-click unsubscribe headers. */
    static Mailer.Mail mail(Workspace w, Signer signer, String to, Draft draft, String why) {
        String unsubscribe = unsubscribeUrl(w, signer, to);
        String text = draft.body() + "\n\n--\n" + w.name() + " · " + w.postalAddress() + "\n" + why
                + "\nTo stop getting these emails: " + unsubscribe + "\n";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("List-Unsubscribe", "<" + unsubscribe + ">");
        headers.put("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
        return new Mailer.Mail(w.sender(), to, draft.subject(), text, headers);
    }
}
