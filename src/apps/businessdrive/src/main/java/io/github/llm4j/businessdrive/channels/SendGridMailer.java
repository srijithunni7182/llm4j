package io.github.llm4j.businessdrive.channels;

import io.github.llm4j.businessdrive.net.Web;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** Sends email through SendGrid's v3 Mail Send API ({@code POST /v3/mail/send}). */
public final class SendGridMailer implements Mailer {

    static final String HOST = "api.sendgrid.com";

    private final Web web;
    private final Supplier<String> apiKey;

    /** @param apiKey the SendGrid API key, resolved per request for {@value #HOST} */
    public SendGridMailer(Web web, Supplier<String> apiKey) {
        this.web = Objects.requireNonNull(web, "web");
        this.apiKey = Objects.requireNonNull(apiKey, "apiKey");
    }

    @Override
    public void send(Mail mail) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("personalizations", List.of(Map.of("to", List.of(Map.of("email", mail.to())))));
        body.put("from", Map.of("email", mail.from()));
        body.put("subject", mail.subject());
        body.put("content", List.of(Map.of("type", "text/plain", "value", mail.text())));
        if (!mail.headers().isEmpty()) body.put("headers", mail.headers());
        Web.Response reply = web.post("https://" + HOST + "/v3/mail/send", Map.of("Authorization", "Bearer " + apiKey.get()), "application/json", Json.write(body));
        if (!reply.ok()) throw new Channel.PublishFailed("SendGrid refused the message (HTTP " + reply.status() + ")");
    }
}
