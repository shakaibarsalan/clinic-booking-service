package dev.shakaib.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs the whole service over HTTP against a real PostgreSQL. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    // SHA-256 of "east-key" and "west-key"
    "booking.clinics.east.zone=America/New_York",
    "booking.clinics.east.key-sha256=3a02794b4f0609988f414a046a47b09cf8f2e215195077a1e9feff8ece3ab440",
    "booking.clinics.west.zone=America/Los_Angeles",
    "booking.clinics.west.key-sha256=9280e1b201f4b9fbcda396755ad1ea0bc4133d29ea7c95a6434a249caf6441e1",
})
@Import(BookingTest.Setup.class)
@ExtendWith(OutputCaptureExtension.class)
class BookingTest {

    private static final Instant NOW = Instant.parse("2027-03-10T15:00:00Z");
    private static final JsonMapper JSON = new JsonMapper();

    @TestConfiguration(proxyBeanMethods = false)
    static class Setup {

        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17-alpine");
        }

        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    static class TestClock extends Clock {

        volatile Instant now = NOW;

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }

    record Reply(int status, JsonNode body) {}

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient db;

    @Autowired
    TestClock clock;

    @Autowired
    BookingService service;

    @Autowired
    TransactionTemplate transaction;

    private final HttpClient http = HttpClient.newHttpClient();
    private long first;
    private long second;
    private long third;

    @BeforeEach
    void threeOpenTimes() {
        clock.now = NOW;
        db.sql("TRUNCATE slots, holds, appointments, appointment_events").update();
        first = slot("east", "2027-03-12T14:30:00Z");   // Friday 9:30 in New York, still winter time
        second = slot("east", "2027-03-15T13:30:00Z");  // Monday 9:30 in New York, after the clocks changed
        third = slot("east", "2027-03-15T14:00:00Z");
    }

    @Test
    void offersOpenTimesInTheClinicsOwnTime() {
        Reply r = get("east", "/slots?reason=checkup");
        assertThat(r.status()).isEqualTo(200);
        assertThat(texts(r.body(), "say")).containsExactly(
                "Friday, March 12 at 9:30 AM", "Monday, March 15 at 9:30 AM", "Monday, March 15 at 10:00 AM");
        assertThat(texts(r.body(), "startsAt")).first().isEqualTo("2027-03-12T09:30:00-05:00");
        assertThat(texts(get("east", "/slots?reason=checkup&from=2027-03-13").body(), "say")).hasSize(2);
        assertThat(get("east", "/slots?reason=surgery").body()).isEmpty();
    }

    @Test
    void aHeldTimeIsNotOfferedToOthersUntilTheHoldRunsOut() {
        assertThat(hold(first, "call-1").status()).isEqualTo(201);
        assertThat(texts(get("east", "/slots?reason=checkup").body(), "say")).hasSize(2);

        Reply other = hold(first, "call-2");
        assertThat(other.status()).isEqualTo(409);
        assertThat(other.body().get("say").asString()).isEqualTo("I'm sorry, that time was just taken.");
        assertThat(texts(other.body().get("alternatives"), "say")).containsExactly("Monday, March 15 at 9:30 AM", "Monday, March 15 at 10:00 AM");

        clock.now = NOW.plus(Duration.ofMinutes(3));
        assertThat(hold(first, "call-2").status()).isEqualTo(201);
        assertThat(book(first, "call-1").status()).isEqualTo(409);
    }

    @Test
    void aCallHoldsOneTimeAtATime() {
        hold(first, "call-1");
        assertThat(hold(second, "call-1").status()).isEqualTo(201);
        assertThat(hold(first, "call-2").status()).isEqualTo(201);
    }

    @RepeatedTest(5)
    void whenFiftyCallersWantTheSameTimeOneGetsIt() {
        List<Reply> replies = together(50, i -> book(first, "call-" + i));
        assertThat(replies).extracting(Reply::status).containsOnly(201, 409);
        assertThat(replies).filteredOn(r -> r.status() == 201).hasSize(1);
        assertThat(booked(first)).isEqualTo(1);
    }

    /** The same as above without relying on luck: the first booking is held open until the second one is waiting. */
    @Test
    void theSecondCallerWaitsForTheFirstAndThenHearsThatTheTimeIsGone() throws Exception {
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Reply> other = transaction.execute(status -> {
                service.book("east", first, "call-1", "Dana Whitfield", "+12125550123");
                Future<Reply> waiting = threads.submit(() -> book(first, "call-2"));
                untilSomeoneWaitsForALock();
                return waiting;
            });
            assertThat(other.get().status()).isEqualTo(409);
        }
    }

    /** While a move waits for one slot it must not sit on the other. That is what makes two moves block each other. */
    @Test
    void aMoveLocksBothSlotsInAFixedOrder() throws Exception {
        String mine = id(book(second, "call-1"));
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Reply> move = transaction.execute(status -> {
                db.sql("SELECT id FROM slots WHERE id = :id FOR UPDATE").param("id", first).query(Long.class).single();
                Future<Reply> waiting = threads.submit(() -> move(mine, first, "call-2"));
                untilSomeoneWaitsForALock();
                db.sql("SELECT id FROM slots WHERE id = :id FOR UPDATE NOWAIT").param("id", second).query(Long.class).single();
                return waiting;
            });
            assertThat(move.get().status()).isEqualTo(200);
        }
    }

    @RepeatedTest(5)
    void theSameRequestSentAgainGivesTheSameAppointment() {
        List<Reply> replies = together(10, i -> book(first, "call-1"));
        assertThat(replies).filteredOn(r -> r.status() == 201).hasSize(1);
        assertThat(replies).filteredOn(r -> r.status() == 200).hasSize(9);
        assertThat(replies).extracting(r -> r.body().get("appointmentId").asString()).containsOnly(id(replies.getFirst()));
        assertThat(events()).containsExactly("booked");
    }

    @Test
    void theSameCallCannotBookOneTimeForTwoPeople() {
        book(first, "call-1");
        Reply r = post("east", "/appointments", Map.of("slotId", first, "callId", "call-1", "patientName", "Someone Else", "phone", "+12125550199"));
        assertThat(r.status()).isEqualTo(409);
        assertThat(booked(first)).isEqualTo(1);
    }

    @RepeatedTest(5)
    void oneCallAskingForTwoHoldsAtOnceEndsWithOne() {
        List<Reply> replies = together(20, i -> hold(i % 2 == 0 ? first : second, "call-1"));
        assertThat(replies).extracting(Reply::status).containsOnly(201);
        assertThat(db.sql("SELECT count(*) FROM holds").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void movingToATakenTimeKeepsTheOldOne() {
        String mine = id(book(first, "call-1"));
        book(second, "call-2");
        assertThat(move(mine, second, "call-3").status()).isEqualTo(409);
        assertThat(booked(first)).isEqualTo(1);

        Reply moved = move(mine, third, "call-3");
        assertThat(moved.body().get("say").asString()).isEqualTo("I've moved it to Monday, March 15 at 10:00 AM.");
        assertThat(booked(first)).isZero();
        assertThat(events()).containsExactly("booked", "booked", "moved");
    }

    @RepeatedTest(5)
    void callersWhoWantEachOthersTimesDoNotBlockEachOther() {
        String a = id(book(first, "call-1"));
        String b = id(book(second, "call-2"));
        List<Reply> replies = together(20, i -> i % 2 == 0 ? move(a, second, "call-3") : move(b, first, "call-4"));
        assertThat(replies).extracting(Reply::status).containsOnly(409);
    }

    @Test
    void aCancelledTimeIsOpenAgain() {
        String mine = id(book(first, "call-1"));
        assertThat(search("+12125550123")).hasSize(1);
        assertThat(cancel("east", mine).body().get("say").asString()).isEqualTo("I've cancelled your appointment on Friday, March 12 at 9:30 AM.");
        assertThat(search("+12125550123")).isEmpty();
        assertThat(cancel("east", mine).status()).isEqualTo(404);
        assertThat(book(first, "call-2").status()).isEqualTo(201);
    }

    @Test
    void aTimeInThePastCannotBeBooked() {
        clock.now = Instant.parse("2027-03-12T14:30:00Z");
        assertThat(book(first, "call-1").status()).isEqualTo(404);
        assertThat(texts(get("east", "/slots?reason=checkup&from=2027-03-01").body(), "say")).hasSize(2);
    }

    @Test
    void aClinicsKeyOpensOnlyThatClinic() {
        String theirs = id(book(first, "call-1"));
        assertThat(send("west", "/slots?reason=checkup", "east-key", null).status()).isEqualTo(401);
        assertThat(send("east", "/slots?reason=checkup", null, null).status()).isEqualTo(401);
        assertThat(send("nowhere", "/slots?reason=checkup", "east-key", null).status()).isEqualTo(401);

        // With its own key, the west clinic still can't reach anything of the east clinic.
        assertThat(cancel("west", theirs).status()).isEqualTo(404);
        assertThat(post("west", "/holds", Map.of("slotId", second, "callId", "call-9")).status()).isEqualTo(404);
        assertThat(post("west", "/appointments/search", Map.of("phone", "+12125550123")).body()).isEmpty();
        assertThat(booked(first)).isEqualTo(1);
    }

    @Test
    void namesTheFieldsThatAreWrong() {
        Reply r = post("east", "/appointments", Map.of("slotId", first, "callId", "call-1", "patientName", " ", "phone", "555-0123"));
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.body().get("fields").toString()).isEqualTo("[\"patientName\",\"phone\"]");
    }

    @Test
    void writesNoPatientDetailsToTheLog(CapturedOutput log) {
        book(first, "call-1");
        book(first, "call-2");
        post("east", "/appointments", Map.of("slotId", second, "callId", "call-1", "patientName", "Dana Whitfield", "phone", "212-555-0123"));
        post("east", "/appointments", Map.of("slotId", "x", "callId", "call-1", "patientName", "Dana Whitfield", "phone", "+12125550123"));
        search("+12125550123");
        // Two errors from the database itself: a character it can't store, and a rule that a row breaks.
        assertThat(post("east", "/appointments", Map.of("slotId", second, "callId", "call-1", "patientName", "Dana Whitfield\0", "phone", "+12125550123")).status()).isEqualTo(500);
        db.sql("ALTER TABLE appointments ADD CONSTRAINT refuse_all CHECK (false) NOT VALID").update();
        assertThat(book(second, "call-1").status()).isEqualTo(500);
        db.sql("ALTER TABLE appointments DROP CONSTRAINT refuse_all").update();
        assertThat(log.getAll()).contains("refuse_all");
        assertThat(log.getAll()).isNotEmpty().doesNotContain("Whitfield", "5550123", "555-0123");
    }

    // Helpers

    private void untilSomeoneWaitsForALock() {
        Instant giveUp = Instant.now().plusSeconds(10);
        while (db.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Integer.class).single() == 0) {
            assertThat(Instant.now()).as("nobody is waiting").isBefore(giveUp);
            Thread.onSpinWait();
        }
    }

    private long slot(String clinic, String startsAt) {
        return db.sql("INSERT INTO slots (clinic, reason, starts_at, minutes) VALUES (:clinic, 'checkup', :at, 30) RETURNING id")
                .param("clinic", clinic).param("at", OffsetDateTime.parse(startsAt)).query(Long.class).single();
    }

    private Reply hold(long slot, String call) {
        return post("east", "/holds", Map.of("slotId", slot, "callId", call));
    }

    private Reply book(long slot, String call) {
        return post("east", "/appointments", Map.of("slotId", slot, "callId", call, "patientName", "Dana Whitfield", "phone", "+12125550123"));
    }

    private Reply move(String appointment, long slot, String call) {
        return post("east", "/appointments/" + appointment + "/move", Map.of("slotId", slot, "callId", call));
    }

    private Reply cancel(String clinic, String appointment) {
        return post(clinic, "/appointments/" + appointment + "/cancel", Map.of("callId", "call-5"));
    }

    private JsonNode search(String phone) {
        return post("east", "/appointments/search", Map.of("phone", phone)).body();
    }

    private int booked(long slot) {
        return db.sql("SELECT count(*) FROM appointments WHERE slot_id = :slot AND status = 'booked'").param("slot", slot).query(Integer.class).single();
    }

    private List<String> events() {
        return db.sql("SELECT what FROM appointment_events ORDER BY id").query(String.class).list();
    }

    private static String id(Reply reply) {
        return reply.body().get("appointmentId").asString();
    }

    private static List<String> texts(JsonNode list, String field) {
        List<String> texts = new ArrayList<>();
        list.forEach(node -> texts.add(node.get(field).asString()));
        return texts;
    }

    private Reply get(String clinic, String path) {
        return send(clinic, path, clinic + "-key", null);
    }

    private Reply post(String clinic, String path, Map<String, Object> body) {
        return send(clinic, path, clinic + "-key", body);
    }

    private Reply send(String clinic, String path, String key, Map<String, Object> body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/clinics/" + clinic + path));
        if (key != null) {
            request.header("X-Api-Key", key);
        }
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), JSON.readTree(response.body()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    interface Call {
        Reply make(int i);
    }

    /** Sends n requests at the same moment. */
    private static List<Reply> together(int n, Call call) {
        CountDownLatch start = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Reply>> replies = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int number = i;
                Callable<Reply> task = () -> {
                    start.await();
                    return call.make(number);
                };
                replies.add(threads.submit(task));
            }
            start.countDown();
            List<Reply> done = new ArrayList<>();
            for (Future<Reply> reply : replies) {
                done.add(reply.get());
            }
            return done;
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }
}
