package io.github.llm4j.examples.tinker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.agent.Tool;
import io.github.llm4j.model.ToolSchema;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Tinker's senses, each one a free public API that needs no key. A sense returns a few plain
 * lines; the model turns them into speech. Arguments only ever fill a query or a path segment,
 * URL-encoded; the host is fixed here and checked again by {@link PolicedWeb}.
 */
final class Senses {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> ACCEPT_JSON = Map.of("Accept", "application/json");
    private static final int TOP_QUAKES = 3;
    private static final int LAUNCHES = 3;
    private static final int HEADLINES = 3;
    private static final int SUMMARY_CHARS = 700;

    private final Web web;
    private final Clock clock;

    Senses(Web web, Clock clock) {
        this.web = Objects.requireNonNull(web, "web");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** All the senses, in the order the prompt lists them. */
    List<Tool> all() {
        return List.of(iss(), weather(), earthquakes(), launches(), spaceNews(), wikipedia(), joke());
    }

    Tool iss() {
        return new Sense(
                "where_is_the_iss",
                "Where the International Space Station is right now: latitude, longitude, altitude,"
                        + " speed, whether it is in sunlight, and the country or ocean below it.",
                ToolSchema.object().build(),
                args -> {
                    JsonNode now = json("https://api.wheretheiss.at/v1/satellites/25544");
                    double lat = now.path("latitude").asDouble();
                    double lon = now.path("longitude").asDouble();
                    JsonNode below =
                            json(
                                    String.format(
                                            Locale.ROOT,
                                            "https://api.wheretheiss.at/v1/coordinates/%.4f,%.4f",
                                            lat,
                                            lon));
                    String country = below.path("country_code").asText("??");
                    return String.format(
                            Locale.ROOT,
                            "ISS at latitude %.2f, longitude %.2f, altitude %.0f km, speed %.0f km/h,"
                                    + " in %s. Below it: %s (time zone %s).",
                            lat,
                            lon,
                            now.path("altitude").asDouble(),
                            now.path("velocity").asDouble(),
                            now.path("visibility").asText("unknown light"),
                            "??".equals(country) ? "open ocean" : "country code " + country,
                            below.path("timezone_id").asText("unknown"));
                });
    }

    Tool weather() {
        return new Sense(
                "weather",
                "The weather now in a city or place: temperature, feels-like, sky, humidity, wind,"
                        + " sunrise, sunset and the moon's phase.",
                ToolSchema.object().string("place", "a city or place name, e.g. Kochi", true).build(),
                args -> {
                    String place = args.text("place", "Kochi");
                    JsonNode root = json("https://wttr.in/" + encode(place) + "?format=j1");
                    JsonNode now = root.path("current_condition").path(0);
                    JsonNode area = root.path("nearest_area").path(0);
                    JsonNode sky = root.path("weather").path(0).path("astronomy").path(0);
                    return String.format(
                            Locale.ROOT,
                            "Weather in %s, %s: %s°C (feels like %s°C), %s, humidity %s%%, wind %s km/h"
                                    + " from the %s. Sunrise %s, sunset %s, moon: %s.",
                            area.path("areaName").path(0).path("value").asText(place),
                            area.path("country").path(0).path("value").asText("?"),
                            now.path("temp_C").asText("?"),
                            now.path("FeelsLikeC").asText("?"),
                            now.path("weatherDesc").path(0).path("value").asText("?").toLowerCase(Locale.ROOT),
                            now.path("humidity").asText("?"),
                            now.path("windspeedKmph").asText("?"),
                            now.path("winddir16Point").asText("?"),
                            sky.path("sunrise").asText("?"),
                            sky.path("sunset").asText("?"),
                            sky.path("moon_phase").asText("?"));
                });
    }

    Tool earthquakes() {
        return new Sense(
                "earthquakes",
                "Earthquakes of magnitude 4.5 or more anywhere on Earth in the last day, strongest"
                        + " first.",
                ToolSchema.object().build(),
                args -> {
                    JsonNode features =
                            json(
                                            "https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/4.5_day.geojson")
                                    .path("features");
                    List<JsonNode> quakes = new ArrayList<>();
                    features.forEach(quakes::add);
                    if (quakes.isEmpty()) return "No earthquakes of magnitude 4.5 or more in the last day.";
                    quakes.sort(
                            Comparator.comparingDouble(
                                            (JsonNode q) -> q.path("properties").path("mag").asDouble())
                                    .reversed());
                    StringBuilder out =
                            new StringBuilder(quakes.size() + " earthquakes of M4.5+ in the last day.");
                    for (JsonNode quake : quakes.subList(0, Math.min(TOP_QUAKES, quakes.size()))) {
                        JsonNode p = quake.path("properties");
                        out.append(
                                String.format(
                                        Locale.ROOT,
                                        " M%.1f %s, %s ago%s.",
                                        p.path("mag").asDouble(),
                                        p.path("place").asText("somewhere"),
                                        ago(Instant.ofEpochMilli(p.path("time").asLong())),
                                        p.path("tsunami").asInt() == 1 ? " (tsunami flag)" : ""));
                    }
                    return out.toString();
                });
    }

    Tool launches() {
        return new Sense(
                "rocket_launches",
                "The next rocket launches anywhere in the world: rocket, mission, provider, pad and"
                        + " time.",
                ToolSchema.object().build(),
                args -> {
                    String from = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS).toString();
                    JsonNode results =
                            json(
                                            "https://ll.thespacedevs.com/2.2.0/launch/upcoming/?mode=list&limit="
                                                    + LAUNCHES
                                                    + "&net__gte="
                                                    + encode(from))
                                    .path("results");
                    if (results.isEmpty()) return "No upcoming launches are listed.";
                    StringBuilder out = new StringBuilder("Next launches:");
                    for (JsonNode launch : results) {
                        Instant net = Instant.parse(launch.path("net").asText(from));
                        out.append(
                                String.format(
                                        Locale.ROOT,
                                        " %s by %s from %s, in %s (%s).",
                                        launch.path("name").asText("?"),
                                        launch.path("lsp_name").asText("?"),
                                        launch.path("location").asText(launch.path("pad").asText("?")),
                                        until(net),
                                        launch.path("status").path("name").asText("?")));
                    }
                    return out.toString();
                });
    }

    Tool spaceNews() {
        return new Sense(
                "space_news",
                "The latest space-flight headlines, newest first, each with a one-line summary.",
                ToolSchema.object().build(),
                args -> {
                    JsonNode results =
                            json("https://api.spaceflightnewsapi.net/v4/articles/?limit=" + HEADLINES)
                                    .path("results");
                    StringBuilder out = new StringBuilder("Latest space news:");
                    for (JsonNode article : results) {
                        out.append(" — ")
                                .append(article.path("title").asText("?"))
                                .append(" (")
                                .append(article.path("news_site").asText("?"))
                                .append("): ")
                                .append(firstSentence(article.path("summary").asText("")));
                    }
                    return out.toString();
                });
    }

    Tool wikipedia() {
        return new Sense(
                "wikipedia",
                "A short encyclopedia summary of a person, place, thing or idea, from Wikipedia.",
                ToolSchema.object().string("topic", "what to look up, e.g. Sojourner rover", true).build(),
                args -> {
                    String topic = args.text("topic", "Robot");
                    JsonNode pages =
                            json(
                                            "https://en.wikipedia.org/w/rest.php/v1/search/page?limit=1&q="
                                                    + encode(topic))
                                    .path("pages");
                    if (pages.isEmpty()) return "Wikipedia has nothing on " + topic + ".";
                    String key = pages.path(0).path("key").asText();
                    JsonNode page =
                            json(
                                    "https://en.wikipedia.org/api/rest_v1/page/summary/"
                                            + encode(key).replace("+", "%20"));
                    String extract = page.path("extract").asText("");
                    if (extract.length() > SUMMARY_CHARS) extract = extract.substring(0, SUMMARY_CHARS) + "…";
                    return page.path("title").asText(topic) + ": " + extract;
                });
    }

    Tool joke() {
        return new Sense(
                "dad_joke",
                "A random, family-friendly dad joke.",
                ToolSchema.object().build(),
                args -> json("https://icanhazdadjoke.com/").path("joke").asText("I forgot the joke."));
    }

    private JsonNode json(String url) throws IOException {
        return JSON.readTree(web.getText(url, ACCEPT_JSON));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    private static String firstSentence(String text) {
        int end = text.indexOf(". ");
        return end > 0 ? text.substring(0, end + 1) : text;
    }

    String ago(Instant then) {
        return human(Duration.between(then, Instant.now(clock)));
    }

    String until(Instant then) {
        Duration left = Duration.between(Instant.now(clock), then);
        return left.isNegative() ? "moments" : human(left);
    }

    private static String human(Duration d) {
        long minutes = Math.max(0, d.toMinutes());
        if (minutes < 60) return minutes + " minutes";
        long hours = minutes / 60;
        if (hours < 48) return hours + " hours";
        return (hours / 24) + " days";
    }
}
