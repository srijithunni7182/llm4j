package io.github.llm4j.businessdrive.store;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The people a workspace may email, with the consent each gave, and the addresses it must never
 * email again. A newsletter goes only to a contact whose consent is confirmed (double opt-in) and
 * who is not suppressed; suppression wins over everything and is never undone by an import. Erasing
 * a contact (a GDPR request) removes their record and suppresses their address, so they are never
 * re-added and emailed by mistake. Addresses are compared in lower case. Thread-safe.
 */
public final class ContactBook {

    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    /**
     * One contact.
     *
     * @param consentSource where they signed up (a form, an event, an import), as a person wrote it
     * @param consentAt when they signed up (ISO instant)
     * @param confirmed whether they confirmed their address (double opt-in)
     */
    public record Contact(String email, String name, String consentSource, String consentAt, boolean confirmed) {}

    /** Why an address is suppressed. */
    public enum Reason { UNSUBSCRIBED, BOUNCED, COMPLAINED, ERASED }

    /** The document on disk. */
    public record Book(Map<String, Contact> contacts, Map<String, Reason> suppressed) {
        /** Copies both maps, keeping their order. */
        public Book {
            contacts = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(contacts));
            suppressed = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(suppressed));
        }
    }

    private final JsonFile<Book> file;

    /** A book kept at {@code file}, or in memory when it is null. */
    public ContactBook(Path file) {
        this.file = new JsonFile<>(file, Book.class, () -> new Book(Map.of(), Map.of()));
    }

    /** The form an address is compared in. */
    public static String normalise(String email) {
        if (email == null) throw new IllegalArgumentException("an email address is empty");
        String e = email.strip().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(e).matches() || e.length() > 254) throw new IllegalArgumentException("not an email address: '" + email + "'");
        return e;
    }

    /** Adds or updates a contact. A suppressed address is refused: it stays suppressed. */
    public synchronized boolean add(Contact contact) {
        String email = normalise(contact.email());
        if (file.get().suppressed().containsKey(email)) return false;
        file.update(b -> {
            Map<String, Contact> contacts = new LinkedHashMap<>(b.contacts());
            contacts.put(email, new Contact(email, contact.name(), contact.consentSource(), contact.consentAt(), contact.confirmed()));
            return new Book(contacts, b.suppressed());
        });
        return true;
    }

    /** Never email {@code email} again, for {@code reason}. */
    public synchronized void suppress(String email, Reason reason) {
        String e = normalise(email);
        file.update(b -> {
            Map<String, Reason> suppressed = new LinkedHashMap<>(b.suppressed());
            suppressed.putIfAbsent(e, reason);
            return new Book(b.contacts(), suppressed);
        });
    }

    /** Erases a contact's record (a GDPR request) and suppresses the address. */
    public synchronized void erase(String email) {
        String e = normalise(email);
        file.update(b -> {
            Map<String, Contact> contacts = new LinkedHashMap<>(b.contacts());
            contacts.remove(e);
            Map<String, Reason> suppressed = new LinkedHashMap<>(b.suppressed());
            suppressed.put(e, Reason.ERASED);
            return new Book(contacts, suppressed);
        });
    }

    /** Whether {@code email} must not be emailed. An address that is not valid counts as suppressed. */
    public synchronized boolean isSuppressed(String email) {
        try {
            return file.get().suppressed().containsKey(normalise(email));
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    /** The contacts a newsletter may go to: confirmed and not suppressed, in the order they were added. */
    public synchronized List<Contact> mailable() {
        Book b = file.get();
        return b.contacts().values().stream().filter(Contact::confirmed).filter(c -> !b.suppressed().containsKey(c.email())).toList();
    }

    /** The contact with {@code email}, if there is one. */
    public synchronized Optional<Contact> find(String email) {
        return Optional.ofNullable(file.get().contacts().get(normalise(email)));
    }

    /** The whole book, for an export. */
    public synchronized Book book() {
        return file.get();
    }
}
