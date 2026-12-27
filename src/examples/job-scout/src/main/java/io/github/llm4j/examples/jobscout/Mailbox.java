package io.github.llm4j.examples.jobscout;

import java.time.LocalDate;
import java.util.List;

/**
 * Where the day's mail comes from. The example reads {@link SampleWorld}; a real one would read IMAP or a mail API,
 * returning only the mails that look like job alerts or recruiter messages.
 */
public interface Mailbox {

    /** A mail: who sent it, its subject and its plain text. */
    record Mail(String from, String subject, String body) {}

    /** The mails that arrived on this day. */
    List<Mail> arrivedOn(LocalDate day);
}
