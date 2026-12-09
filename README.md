# LaunchCheck

An autonomous pre-launch load tester for apps built with AI ("vibe coding"), built with **Java**, **Spring Boot**, and **virtual threads**. You give it a target app and your business numbers. It discovers the endpoints on its own, tests them under staged load, decides whether the app is ready, and states what to change and what it could not check.

> **Hackathon Project** — DGD Kolachi, built in a two-hour sprint.
> The verdict banner is **red** for NOT READY and **green** when the app passes.

---

## Screenshots

### Input Screen
![Input](pictures/main_page.png)

### Test Running
![Running](pictures/main_page_while_running.png)

### Report — Verdict, Diagnosis, Proposed Changes & Limitations
![Report](pictures/result_1.png)

### Fix Prompts & Known Limitations
![Fix Prompts](pictures/result_2.png)

### Findings Ranked by Business Impact
![Findings](pictures/result_4.png)

### Stage-by-Stage Results
![Stage Results](pictures/result_5.png)

---

## Business Problem

People who build apps with AI tools usually test with one user and then launch. They cannot read the code or the logs, so they only learn about problems from symptoms: slow pages, failed orders, missing payments. By then real customers are affected.

Existing load-testing tools need scripting skills and return raw graphs. LaunchCheck takes **business inputs** (how many users, what peak) and returns a **decision**: ready or not, where it breaks, and what to fix first.

---

## Features

### Business Input to Load Profile
Enter registered users and expected peak %. LaunchCheck works out the expected concurrent users, shows the formula, and builds six stages at 10%, 25%, 50%, 100%, 150% and 200% of that number. Registered users and concurrent users are very different numbers, and this conversion is the core of the tool.

### Automatic Endpoint Discovery
No endpoint list needed. The agent tries these sources in order:

1. A live OpenAPI / Swagger spec
2. Spring Boot Actuator route mappings
3. A static scan of the project's Spring source (controllers, request parameters, request bodies)
4. A basic root and health probe as a last resort

It generates sample payloads for POST routes, assigns each endpoint a criticality weight (checkout outranks a product list), and skips destructive `DELETE` routes and internal `/actuator` and `/error` routes, listing what it skipped.

### Staged Load Test
A custom runner built on Java's `HttpClient` and virtual threads runs all discovered endpoints concurrently, split by weight. Each stage records request counts, errors, p50 and p95 latency, and HTTP status counts. A full run takes about 30 seconds.

### Verdict and Breaking Point
A stage counts as broken when p95 latency is over 2000 ms or the error rate is over 5%. The app is **Ready** only if it has no breaking point, or the breaking point sits above the expected concurrent users.

### Findings Ranked by Business Impact
Each endpoint gets an impact score from its error rate, its latency, and its criticality weight, so a failing checkout ranks above a slow list page.

### Code-Level Insights
The source scan flags known weak patterns and attaches a concrete fix to each:

| Detected in the source | Proposed change |
|---|---|
| `findAll()` with no pagination | Accept a `Pageable` and return a bounded page |
| `Thread.sleep()` inside a `@Transactional` method | Move slow work outside the transaction so connections are not held idle |
| `findByUserId()` on a field with no index | Add a JPA index on the entity |
| A small Hikari connection pool | Raise the pool size and shorten transaction hold times |

### Explanations That Never Invent Numbers
The code produces every number. An explainer turns the result into plain language with labelled claims (`[OBSERVED]` vs `[SUSPECTED]`) and paste-ready fix prompts. It can use the Gemini API when a key is configured and falls back to a built-in explainer otherwise, so the tool works with no key at all.

### Known Limitations Section
Every report ends with what the tool could not see: placeholder payload values, no human think-time, dynamic routes the static scan may miss, and the difference between a single-machine test and real traffic.

---

## Safety

A load generator can be misused, so LaunchCheck is locked down by design:

- Targets are restricted to the local machine (loopback addresses only)
- Concurrent virtual users are capped at 500
- It cannot be pointed at someone else's website

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 3 |
| Concurrency | Virtual threads, `java.net.http.HttpClient` |
| UI | Thymeleaf |
| AI (optional) | Gemini API with a deterministic fallback |
| Build Tool | Maven (multi-module) |
| Tests | JUnit 5 |

---

## Project Structure

```text
launchcheck/
├── pom.xml                # parent pom
├── victim-app/            # deliberately weak demo target
└── launchcheck/           # the testing tool
    └── src/main/java/com/launchcheck/
        ├── safety/        # TargetGuard
        ├── profile/       # LoadProfileCalculator
        ├── discovery/     # EndpointDiscoveryAgent, LocalSourceScanner
        ├── runner/        # HttpLoadRunner
        ├── analysis/      # BreakingPointDetector, ImpactScorer, VerdictEngine
        ├── ai/            # GeminiExplainer, FallbackExplainer
        ├── service/       # TestPipelineService, ReportStore
        ├── model/         # records shared across the pipeline
        └── web/           # TestController
```

Pipeline: `guard -> discover -> calculate -> run -> evaluate -> explain -> store`

### The Demo Target

`victim-app` is a small Spring Boot app that is weak on purpose, so there is something real to find:

- `GET /products` returns all 5,000 rows with no pagination
- `GET /orders` scans 50,000 orders with no index on `userId`
- `POST /checkout` holds a database connection and sleeps inside a transaction
- The database connection pool is limited to 3

On the run shown above, the source scan flagged all four of these weaknesses without being told where to look.

---

## Run It

Requires Java 21 or newer and Maven. Start the demo target first, then the tool, each in its own terminal:

```bash
# Terminal 1: demo target (port 8081)
mvn -f victim-app/pom.xml spring-boot:run

# Terminal 2: LaunchCheck (port 8080)
mvn -f launchcheck/pom.xml spring-boot:run
```

Open LaunchCheck in your browser on port 8080, enter the target's base address, registered users, and expected peak %, and run it. The Local Source Path can stay blank when the project sits next to the tool.

For AI-written explanations, export a `GEMINI_API_KEY` in the terminal before starting. Never commit the key.

---

## Key Implementation Challenges

**Deciding what "ready" means.** A test result alone says nothing. The verdict compares the first stage that crosses a threshold against the expected concurrent users, so the same app can be Ready for 500 users and Not Ready for 20,000.

**Concurrent load without a load-testing library.** The runner splits virtual users across endpoints by weight, enforces a hard deadline per stage, and counts timeouts and non-2xx responses as errors, all with the standard library.

**Discovery without an endpoint list.** The agent falls back from OpenAPI to Actuator to source scanning, and it has to synthesize valid-looking request bodies from record and DTO definitions.

**Honest results.** Causes from status codes and latency are labelled as suspected heuristics, and the report says so.

---

## Limitations

- **Estimates, not guarantees.** The tool and the target ran on the same machine in the run shown, so numbers depend on that hardware, and a staging environment is not production.
- **Local targets only, by design.** It is not yet a hosted service.
- **Discovery is strongest for Spring projects.** Other stacks need an OpenAPI spec or manual endpoints.
- **Payloads are synthesized.** Real authentication, validation rules, and unique-key constraints may behave differently.
- **Causes are suspected, not proven.** Confirm with query plans, thread dumps, or connection-pool metrics.
- Run history is held in memory and resets on restart.

---

## Roadmap

- Hosted version: both apps in one container, with access control on the run action
- Ownership verification (DNS or file) before testing any non-local target
- Discovery for Node and Next.js apps
- A sandbox-only payment flow check: double charges, missing webhooks, oversold stock
- Database capacity checks: storage projection, indexes, connection limits
- Ask-your-report Q&A grounded in the test evidence
- Fix, re-test, and before/after comparison

---

## What I Learned

- Designing a multi-stage pipeline where code decides and AI only explains
- Concurrency with virtual threads, deadlines, and timeouts, and why latency percentiles beat averages
- Translating business inputs (registered users, peak %) into a realistic technical load profile
- Static source analysis for common performance mistakes in Spring apps
- Safety design for a tool that can generate heavy traffic
- Debugging in a real workflow: port conflicts, JDK mismatches, and git credentials under a deadline

---

## Author

**Muhammad Ammar Saleem** — @m2ammar
BSCS Data Science, KSBL Karachi

## Contributors

- *Anum Imran*
- *Habiba Imtiaz*
- *Amna Nadeem*
- *Zainab Fatima*
- *Mahnoor Fatima*
