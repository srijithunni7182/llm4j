package io.github.llm4j.examples.tinker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.agent.Tool;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SensesTest {

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");
    private final FakeWeb web = new FakeWeb();
    private final Senses senses = new Senses(web, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void offersEverySenseWithADescriptionAndASchema() {
        assertThat(senses.all())
                .extracting(Tool::getName)
                .containsExactly(
                        "where_is_the_iss", "weather", "earthquakes", "rocket_launches",
                        "space_news", "wikipedia", "dad_joke");
        assertThat(senses.all()).allSatisfy(t -> {
            assertThat(t.getDescription()).isNotBlank();
            assertThat(t.getParametersSchema()).containsEntry("type", "object");
        });
    }

    @Test
    void theIssTrackerSaysWhereTheStationIsAndWhatIsBelow() throws Exception {
        web.answer("https://api.wheretheiss.at/v1/satellites/25544",
                        "{\"latitude\":9.9,\"longitude\":76.3,\"altitude\":415.2,\"velocity\":27600,\"visibility\":\"daylight\"}")
                .answer("https://api.wheretheiss.at/v1/coordinates/9.9000,76.3000",
                        "{\"country_code\":\"IN\",\"timezone_id\":\"Asia/Kolkata\"}");

        String reading = senses.iss().execute(Map.of());

        assertThat(reading)
                .contains("latitude 9.90", "altitude 415 km", "27600 km/h", "daylight",
                        "country code IN", "Asia/Kolkata");
    }

    @Test
    void overTheOceanTheIssTrackerSaysSo() throws Exception {
        web.answer("https://api.wheretheiss.at/v1/satellites/", "{\"latitude\":0,\"longitude\":-150}")
                .answer("https://api.wheretheiss.at/v1/coordinates/", "{\"country_code\":\"??\"}");

        assertThat(senses.iss().execute(Map.of())).contains("open ocean");
    }

    @Test
    void theWeatherVaneEncodesThePlaceAndReadsTheSky() throws Exception {
        web.answer("https://wttr.in/", """
                {"current_condition":[{"temp_C":"26","FeelsLikeC":"30","humidity":"88","windspeedKmph":"5",
                  "winddir16Point":"E","weatherDesc":[{"value":"Light rain shower"}]}],
                 "nearest_area":[{"areaName":[{"value":"New York"}],"country":[{"value":"USA"}]}],
                 "weather":[{"astronomy":[{"sunrise":"06:24 AM","sunset":"06:01 PM","moon_phase":"Waning Gibbous"}]}]}
                """);

        String reading = senses.weather().execute(Map.of("place", "New York/../etc"));

        assertThat(web.lastUrl()).isEqualTo("https://wttr.in/New+York%2F..%2Fetc?format=j1");
        assertThat(reading).contains("New York, USA", "26°C", "feels like 30°C", "light rain shower",
                "Sunrise 06:24 AM", "Waning Gibbous");
    }

    @Test
    void theSeismographPutsTheStrongestQuakesFirst() throws Exception {
        web.answer("https://earthquake.usgs.gov/", """
                {"features":[
                  {"properties":{"mag":4.6,"place":"Small place","time":%d,"tsunami":0}},
                  {"properties":{"mag":6.2,"place":"Big place","time":%d,"tsunami":1}},
                  {"properties":{"mag":5.0,"place":"Middle place","time":%d,"tsunami":0}},
                  {"properties":{"mag":4.5,"place":"Tiny place","time":%d,"tsunami":0}}]}
                """.formatted(NOW.minusSeconds(600).toEpochMilli(), NOW.minusSeconds(7200).toEpochMilli(),
                        NOW.minusSeconds(3 * 86400).toEpochMilli(), NOW.toEpochMilli()));

        String reading = senses.earthquakes().execute(Map.of());

        assertThat(reading).startsWith("4 earthquakes");
        assertThat(reading.indexOf("M6.2 Big place, 2 hours ago (tsunami flag)"))
                .isLessThan(reading.indexOf("M5.0 Middle place, 3 days ago"))
                .isLessThan(reading.indexOf("M4.6 Small place, 10 minutes ago"));
        assertThat(reading).doesNotContain("Tiny place");
    }

    @Test
    void aQuietDayIsReportedAsQuiet() throws Exception {
        web.answer("https://earthquake.usgs.gov/", "{\"features\":[]}");

        assertThat(senses.earthquakes().execute(Map.of())).startsWith("No earthquakes");
    }

    @Test
    void theLaunchRadarAsksOnlyForFutureLaunchesAndCountsDown() throws Exception {
        web.answer("https://ll.thespacedevs.com/", """
                {"results":[{"name":"Falcon 9 | Demo","lsp_name":"SpaceX","location":"Cape Canaveral",
                  "net":"2026-11-28T14:00:00Z","status":{"name":"Go for Launch"}}]}
                """);

        String reading = senses.launches().execute(Map.of());

        assertThat(web.lastUrl()).contains("net__gte=2026-11-27T12%3A00%3A00Z");
        assertThat(reading).contains("Falcon 9 | Demo by SpaceX from Cape Canaveral, in 26 hours (Go for Launch)");
    }

    @Test
    void theNewsAntennaReadsHeadlinesWithTheirFirstSentence() throws Exception {
        web.answer("https://api.spaceflightnewsapi.net/", """
                {"results":[{"title":"Artemis rolls out","news_site":"NASA","summary":"The rocket moved. Then it stopped."}]}
                """);

        assertThat(senses.spaceNews().execute(Map.of()))
                .contains("Artemis rolls out (NASA): The rocket moved.")
                .doesNotContain("Then it stopped");
    }

    @Test
    void theEncyclopediaSearchesThenSummarisesTheBestPage() throws Exception {
        web.answer("https://en.wikipedia.org/w/rest.php/v1/search/page", "{\"pages\":[{\"key\":\"Sojourner_(rover)\"}]}")
                .answer("https://en.wikipedia.org/api/rest_v1/page/summary/",
                        "{\"title\":\"Sojourner (rover)\",\"extract\":\"A rover on Mars.\"}");

        String reading = senses.wikipedia().execute(Map.of("topic", "the first Mars rover"));

        assertThat(web.calls.get(0).url()).endsWith("q=the+first+Mars+rover");
        assertThat(web.lastUrl()).endsWith("/page/summary/Sojourner_%28rover%29");
        assertThat(reading).isEqualTo("Sojourner (rover): A rover on Mars.");
    }

    @Test
    void theEncyclopediaAdmitsWhenItKnowsNothing() throws Exception {
        web.answer("https://en.wikipedia.org/", "{\"pages\":[]}");

        assertThat(senses.wikipedia().execute(Map.of("topic", "zzqx"))).isEqualTo("Wikipedia has nothing on zzqx.");
    }

    @Test
    void theJokeModuleTellsAJoke() throws Exception {
        web.answer("https://icanhazdadjoke.com/", "{\"joke\":\"Hare spray.\"}");

        assertThat(senses.joke().execute(Map.of())).isEqualTo("Hare spray.");
        assertThat(web.calls.get(0).headers()).containsEntry("Accept", "application/json");
    }

    @Test
    void aFailingServiceIsAFailedReadingNotAnInventedOne() {
        web.answer("https://icanhazdadjoke.com/", 503, "down");

        assertThatThrownBy(() -> senses.joke().execute(Map.of()))
                .isInstanceOf(IOException.class)
                .hasMessage("the service at icanhazdadjoke.com said HTTP 503");
    }

    @Test
    void argumentsFromTheModelAreTrimmedAndBounded() {
        Sense.Arguments args = new Sense.Arguments(Map.of("place", "  " + "x".repeat(500) + " ", "blank", " "));

        assertThat(args.text("place", "?")).hasSize(Sense.Arguments.MAX_TEXT);
        assertThat(args.text("blank", "fallback")).isEqualTo("fallback");
        assertThat(new Sense.Arguments(null).text("any", "fallback")).isEqualTo("fallback");
    }
}
