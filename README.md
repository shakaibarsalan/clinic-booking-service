# Clinic booking service

[![checks](https://github.com/shakaibarsalan/clinic-booking-service/actions/workflows/checks.yml/badge.svg)](https://github.com/shakaibarsalan/clinic-booking-service/actions/workflows/checks.yml)

The part behind a clinic's phone agent that knows the calendar. The agent talks to the patient, and this service answers what it asks during the call: which times are free, keep this one for a moment, book it, move it, cancel it. Java 25, Spring Boot and PostgreSQL.

It is the Java counterpart to [clinic-phone-agent](https://github.com/shakaibarsalan/clinic-phone-agent), my phone agent in Python. The two are separate projects and are not connected yet. The clinics and patients in the demo are made up, and it has not been used in a real clinic.

## Try it

```
docker compose up -d --build
./demo/call.sh
```

The script (it needs curl and jq) plays the requests of a few calls:

```
- Call 1 asks for a checkup
  Wednesday, December 23 at 9:00 AM
  Wednesday, December 23 at 9:30 AM
  Wednesday, December 23 at 10:00 AM
- Call 1 likes the first one, so it is held
  I can offer Wednesday, December 23 at 9:00 AM. Shall I book it?
- Call 2 wants the same time
  I'm sorry, that time was just taken. Next: Wednesday, December 23 at 9:30 AM
- Call 1 says yes
  You're booked for Wednesday, December 23 at 9:00 AM.
- The line was slow, so the same request arrives again
  You're booked for Wednesday, December 23 at 9:00 AM.
  (same appointment, not a second one)
- Later Dana calls again and wants to move it
  You have an appointment on Wednesday, December 23 at 9:00 AM.
- It moves
  I've moved it to Wednesday, December 23 at 9:30 AM.
```

## What goes wrong on the phone, and what the service does

**Two callers want the same time.** Every change to a slot first locks its row in the database, so the second request waits and then sees what the first one did. A test sends 50 bookings for one slot at the same moment, and exactly one gets it. A unique index in the database backs this up in case the code changes.

**The caller needs a moment.** The agent reads the time back and waits for a yes. Meanwhile the slot is held for that call for three minutes. After that it's free again, with no cleanup job.

**The phone platform sends the same request twice** because the first answer was slow. The same call booking the same slot gets the same appointment back.

**Someone moves an appointment to a time that is gone.** Moving is one transaction, so the old time stays booked. Slots are always locked in the same order, otherwise two callers who want each other's times would block each other.

**Silence while the agent looks things up.** When a time is taken, the answer already contains the next three free ones. Answers come with a `say` sentence, in the clinic's own time zone, that the agent can read out as it is.

**Patient details end up in logs.** Names and phone numbers are never logged. Searching by phone number is a POST, because URLs end up in access logs. A test makes good and bad requests, provokes two database errors, and looks for the details in the log.

**One clinic reaching another's calendar.** Each clinic has its own key, and every query is limited to that clinic.

## Requests

All of them start with `/clinics/{clinic}` and need the clinic's `X-Api-Key`.

| | |
|---|---|
| `GET /slots?reason=checkup&from=2027-01-11` | The next free times |
| `POST /holds` | Keep a slot for this call |
| `POST /appointments` | Book it |
| `POST /appointments/search` | A patient's upcoming appointments, by phone number |
| `POST /appointments/{id}/move` | Another time |
| `POST /appointments/{id}/cancel` | Cancel |

Errors use the standard problem format (RFC 9457). Those the patient should hear about have a `say` sentence too.

## Tests

`mvn verify` runs 16 tests against a real PostgreSQL, nearly everything over HTTP. Four of them fire many requests at once and repeat five times. Two others hold a transaction open until the next request is waiting, because firing many at once can miss a missing lock by luck. It did, once, while I was building this. You need Java 25, Maven and Docker.

Another job takes out one safeguard at a time (the lock, the fixed order, the check for repeated requests) and fails if the tests don't notice.

## What is missing for real use

- Slots come from a table. A real clinic's calendar lives in its records system, so this would need a sync or a direct connection.
- Whoever knows a phone number can ask for its appointments. A real agent has to check a second detail, such as the date of birth, before reading anything out.
- Keys are set in the configuration. There's no way yet to change one without a restart.
- Handling real patient data in the US needs more than careful code: agreements with every provider involved, access reviews, encryption and retention rules.

## Where things are

`BookingService` has the rules and all the SQL, and it's the file to read first. `BookingController` turns requests into calls and answers into sentences, `ClinicKeys` checks the keys, and the tables are in `src/main/resources/db/migration`.

---

Muhammad Shakaib Arsalan, [shakaib.dev](https://shakaib.dev). MIT license.
