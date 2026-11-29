package io.github.llm4j.businessdrive.workspace;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One brand or product that BusinessDrive markets: where its facts come from, the channels it may
 * publish on, who works on it and what it may spend. A workspace is configuration a person writes;
 * no model ever changes it. Every rule is checked when it is made, so a run never meets a half-valid
 * workspace.
 *
 * @param id the workspace's name in URLs, schedules and folders: lower case letters, digits and dashes
 * @param name the brand or product's name as people read it
 * @param productUrl where a tracked link finally sends a reader (https)
 * @param publicBaseUrl where this BusinessDrive is reachable from the internet (https), for tracked
 *     links and unsubscribe pages
 * @param owner the address that gets the weekly report and the credit alerts
 * @param sender the address newsletters and outreach are sent from
 * @param postalAddress the sender's postal address, which every marketing email must carry
 * @param mailSecret the name of the email provider's API key in the secret store; empty when the
 *     workspace sends no email
 * @param sources where the product's facts are read from
 * @param channels the channels it may publish on, by name
 * @param credits what it may spend on models
 * @param people who may approve what, and who administers it
 * @param leadTokenSha256 the SHA-256 (hex) of the token a form or CRM sends with each lead; empty
 *     when the workspace takes no leads by webhook
 */
public record Workspace(
        String id,
        String name,
        String productUrl,
        String publicBaseUrl,
        String owner,
        String sender,
        String postalAddress,
        String mailSecret,
        List<Source> sources,
        Map<String, ChannelSettings> channels,
        Credits credits,
        List<Person> people,
        String leadTokenSha256) {

    /** The channels BusinessDrive can publish on. Instagram is read as a source only: a post there needs an image. */
    public static final Set<String> PUBLISHING_CHANNELS = Set.of("linkedin", "x", "facebook", "blog");

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,39}");
    private static final Pattern SECRET_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    /** Checks every rule; see the record's description. */
    public Workspace {
        Objects.requireNonNull(id, "id");
        if (!ID.matcher(id).matches())
            throw new IllegalArgumentException("a workspace id is lower case letters, digits and dashes, starting with a letter: not '" + id + "'");
        requireText(name, "name");
        requireHttps(productUrl, "productUrl");
        requireHttps(publicBaseUrl, "publicBaseUrl");
        requireEmail(owner, "owner");
        requireEmail(sender, "sender");
        requireText(postalAddress, "postalAddress");
        mailSecret = mailSecret == null ? "" : mailSecret.strip();
        if (!mailSecret.isEmpty()) requireSecretName(mailSecret, "mailSecret");
        sources = List.copyOf(Objects.requireNonNull(sources, "sources"));
        if (sources.isEmpty()) throw new IllegalArgumentException("workspace " + id + " names no source to read the product's facts from");
        channels = Map.copyOf(Objects.requireNonNull(channels, "channels"));
        for (String channel : channels.keySet()) {
            if (!PUBLISHING_CHANNELS.contains(channel))
                throw new IllegalArgumentException("workspace " + id + " names the channel '" + channel + "': BusinessDrive publishes on "
                        + new java.util.TreeSet<>(PUBLISHING_CHANNELS) + (channel.equals("instagram") ? " (Instagram is a source only: a post there needs an image)" : ""));
        }
        Objects.requireNonNull(credits, "credits");
        people = List.copyOf(Objects.requireNonNull(people, "people"));
        leadTokenSha256 = leadTokenSha256 == null ? "" : leadTokenSha256.toLowerCase(Locale.ROOT);
        if (!leadTokenSha256.isEmpty() && !leadTokenSha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("the lead token of workspace " + id + " must be given as its SHA-256 in hex");
        if (people.stream().noneMatch(p -> p.roles().contains(Role.ADMIN)))
            throw new IllegalArgumentException("workspace " + id + " has no admin: name at least one person with the role admin");
    }

    /** The settings of {@code channel}, if this workspace publishes there. */
    public Optional<ChannelSettings> channel(String channel) {
        return Optional.ofNullable(channels.get(channel));
    }

    /** The person called {@code name}, if they work on this workspace. */
    public Optional<Person> person(String name) {
        return people.stream().filter(p -> p.name().equals(name)).findFirst();
    }

    /**
     * A source of facts about the product.
     *
     * @param secret the name of the credential in the secret store, never the credential: required
     *     for a Facebook page or an Instagram account, optional for GitHub (a public repository needs
     *     none), unused for a website
     */
    public record Source(Kind kind, String location, String secret) {

        /** Where facts can be read from. */
        public enum Kind {
            /** A public GitHub repository, as {@code owner/name}: its description, README and latest releases. */
            GITHUB,
            /** A page of the product's own website (https). */
            WEBSITE,
            /** A Facebook page the company owns, by its page id, read through the Graph API. */
            FACEBOOK,
            /** An Instagram professional account the company owns, by its user id, read through the Graph API. */
            INSTAGRAM
        }

        /** Checks the location's form for its kind. */
        public Source {
            Objects.requireNonNull(kind, "kind");
            requireText(location, "location");
            secret = secret == null ? "" : secret.strip();
            if (!secret.isEmpty()) requireSecretName(secret, "a source's secret");
            if ((kind == Kind.FACEBOOK || kind == Kind.INSTAGRAM) && secret.isEmpty())
                throw new IllegalArgumentException("a " + kind.name().toLowerCase(Locale.ROOT) + " source needs the name of its access token in the secret store (secret)");
            switch (kind) {
                case GITHUB -> {
                    if (!location.matches("[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}"))
                        throw new IllegalArgumentException("a github source is owner/name, not '" + location + "'");
                }
                case WEBSITE -> requireHttps(location, "a website source");
                case FACEBOOK, INSTAGRAM -> {
                    if (!location.matches("[0-9]{1,30}"))
                        throw new IllegalArgumentException("a " + kind.name().toLowerCase(Locale.ROOT) + " source is the numeric id of a page or account you own, not '" + location + "'");
                }
            }
        }
    }

    /**
     * How BusinessDrive publishes on one channel.
     *
     * @param target the page, organisation or account to publish to (its meaning depends on the
     *     channel; empty where the credential alone names it)
     * @param secret the name of the credential in the secret store, never the credential itself
     * @param ceiling the most autonomy the channel may earn; a person sets it
     */
    public record ChannelSettings(String target, String secret, Ceiling ceiling) {

        /** Checks that a secret is named and a ceiling given. */
        public ChannelSettings {
            target = target == null ? "" : target.strip();
            requireSecretName(secret, "a channel's secret");
            Objects.requireNonNull(ceiling, "ceiling");
        }
    }

    /** The most autonomy a channel may earn. */
    public enum Ceiling {
        /** Every post is approved by a person, however good the record. */
        ASKS,
        /** The channel may post on its own once it has earned it, with spot checks. */
        ACTS
    }

    /**
     * What a workspace may spend on models in a calendar month (in the currency of the price table).
     *
     * @param monthlyAllowance the most a month may cost
     * @param perRunReserve what must be left before a run may start: at least the most one run can cost
     * @param alertPercent the share of the allowance at which the owner is warned, 1 to 100
     */
    public record Credits(BigDecimal monthlyAllowance, BigDecimal perRunReserve, int alertPercent) {

        /** Checks the amounts are positive and the reserve fits in the allowance. */
        public Credits {
            Objects.requireNonNull(monthlyAllowance, "monthlyAllowance");
            Objects.requireNonNull(perRunReserve, "perRunReserve");
            if (monthlyAllowance.signum() <= 0) throw new IllegalArgumentException("the monthly allowance must be more than zero");
            if (perRunReserve.signum() <= 0) throw new IllegalArgumentException("the per-run reserve must be more than zero");
            if (perRunReserve.compareTo(monthlyAllowance) > 0)
                throw new IllegalArgumentException("the per-run reserve is larger than the whole monthly allowance");
            if (alertPercent < 1 || alertPercent > 100) throw new IllegalArgumentException("alertPercent is 1 to 100, not " + alertPercent);
        }
    }

    /**
     * Someone who works on the workspace.
     *
     * @param tokenSha256 the SHA-256 of their API token, in hex; the token itself is never stored
     */
    public record Person(String name, String email, Set<Role> roles, String tokenSha256) {

        /** Checks the name, the address, the roles and the token's form. */
        public Person {
            requireText(name, "a person's name");
            requireEmail(email, "a person's email");
            roles = Set.copyOf(Objects.requireNonNull(roles, "roles"));
            if (roles.isEmpty()) throw new IllegalArgumentException(name + " has no role");
            tokenSha256 = tokenSha256 == null ? "" : tokenSha256.toLowerCase(Locale.ROOT);
            if (!tokenSha256.isEmpty() && !tokenSha256.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("the token of " + name + " must be given as its SHA-256 in hex");
        }
    }

    /** What a person may do. */
    public enum Role {
        /** Plans campaigns and reads results. */
        MARKETER,
        /** Approves or declines posts. */
        BRAND_APPROVER,
        /** Approves every email to contacts and prospects, and owns the policies. */
        COMPLIANCE,
        /** Administers the workspace, and may freeze every send. */
        ADMIN
    }

    static void requireText(String value, String what) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(what + " is empty");
    }

    static void requireSecretName(String value, String what) {
        if (value == null || !SECRET_NAME.matcher(value).matches())
            throw new IllegalArgumentException(what + " names a secret in the secret store: a letter, then letters, digits, _ or -, not '" + value + "'");
    }

    static void requireEmail(String value, String what) {
        if (value == null || !EMAIL.matcher(value).matches()) throw new IllegalArgumentException(what + " is not an email address: '" + value + "'");
    }

    static void requireHttps(String value, String what) {
        requireText(value, what);
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(what + " is not a valid address: '" + value + "'", e);
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null)
            throw new IllegalArgumentException(what + " must be an https address, not '" + value + "'");
    }
}
