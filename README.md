# LaunchCheck

**An autonomous pre-launch load tester for apps built with AI ("vibe coding").**
Give it a URL and your business numbers. It finds the endpoints, tests them under staged load, tells you whether the app is ready, and says what to change and what it could not check.

> Built in a two-hour sprint for DGD Kolachi. Live demo link: it only works while the author's laptop is running, so please see the demo video instead.

---

## The problem

People who build apps with AI tools often test with one user and then launch. They cannot read the code or the logs, so they only learn about problems from symptoms: slow pages, failed orders, missing payments. By then real users are affected.

Existing load-testing tools need scripting skills and return raw graphs. LaunchCheck takes **business inputs** and returns a **decision**.

## What it does

1. **Business input to load profile.** You enter registered users and expected peak %. It works out expected concurrent users (shown as an editable formula) and builds six stages at 10%, 25%, 50%, 100%, 150% and 200% of that number (5 seconds each).
2. **Endpoint discovery.** No endpoint list needed. The agent tries, in order:
   1. a live OpenAPI/Swagger spec (`/v3/api-docs`, `/openapi.json`, `/swagger.json`)
   2. Spring Boot Actuator mappings (`/actuator/mappings`)
   3. a scan of local Spring source code (controllers, request params and bodies, and static weak spots)
   4. a basic root/health probe as a last resort

   It skips destructive `DELETE` routes and `/actuator/**`, `/error`, and lists what it skipped.
3. **Staged load test.** A load runner (Java `HttpClient` with virtual threads) hits all discovered endpoints concurrently and records request counts, errors, p50/p95 latency and status codes per stage.
4. **Verdict.** A stage counts as broken if p95 latency is over 2000 ms or the error rate is over 5%. The app is **Ready** only if it has no breaking point, or the breaking point is above the expected concurrent users.
5. **Findings ranked by business impact.** Each endpoint gets an impact score from its error rate, its latency and a criticality weight, so a slow checkout ranks above a slow product list.
6. **Proposed changes and limitations.** The report lists suggested fixes, paste-ready fix prompts and a "known limitations" section.

**The code produces every number. The AI only explains them.** If no `GEMINI_API_KEY` is set (or the call fails), a built-in fallback explainer writes the explanation, so the tool works without any API key.

## Safety

LaunchCheck is a load generator, so it is locked down on purpose:

- The target host must be `localhost` or `127.0.0.1`. Anything else is rejected.
- Concurrent virtual users are capped at 500.
- It cannot be pointed at someone else's website.

## Repository layout

```
launchcheck/              (repo root, parent pom)
├── victim-app/           deliberately weak demo app (port 8081)
└── launchcheck/          the testing tool (port 8080)
    └── src/main/java/com/launchcheck/
        ├── safety/       TargetGuard
        ├── profile/      LoadProfileCalculator
        ├── discovery/    EndpointDiscoveryAgent, LocalSourceScanner
        ├── runner/       HttpLoadRunner
        ├── analysis/     BreakingPointDetector, ImpactScorer, VerdictEngine
        ├── ai/           GeminiExplainer, FallbackExplainer
        ├── service/      TestPipelineService, ReportStore
        └── web/          TestController (+ Thymeleaf pages)
```

Pipeline: `guard -> discover -> calculate -> run -> evaluate -> explain -> store`

### The demo target (`victim-app`)

A small Spring Boot app, weak on purpose so there is something to find:

- `GET /products` returns all 5,000 rows with no pagination
- `GET /orders?userId=` scans 50,000 orders with no index on `userId`
- `POST /checkout` holds a database connection and sleeps about 50 ms inside a transaction
- the database connection pool is limited to 3

## Run it locally

**Requirements:** Java 21 or newer, Maven.

```bash
# Terminal 1: the demo target
mvn -f victim-app/pom.xml spring-boot:run        # http://localhost:8081

# Terminal 2: LaunchCheck
mvn -f launchcheck/pom.xml spring-boot:run       # http://localhost:8080
```

Then open **http://localhost:8080** and enter:

| Field | Example |
|---|---|
| Target Base URL | `http://localhost:8081` |
| Registered Users | `2000` |
| Expected Peak (%) | `10` |
| Local Source Path | leave blank (or the path to `victim-app`) |

A run takes about a minute. Open the report from **Recent Runs**.

**Optional AI explanations:** set `GEMINI_API_KEY` in your terminal before starting LaunchCheck. Never commit the key.

```bash
export GEMINI_API_KEY=your_key_here
```

**Port already in use?** Find and stop the old process: `lsof -i :8080`, then `kill <PID>`.

## Screenshots

<!-- Add your screenshots here, for example: -->
<!-- ![Input form](docs/form.png) -->
<!-- ![Report](docs/report.png) -->

## Limitations (what it cannot do yet)

- **Estimates, not guarantees.** Results depend on the machine running the test; staging is not production.
- **Localhost only, by design.** It tests apps running on the same machine, so it is not yet a hosted service.
- **Endpoint discovery works best for Spring apps** (OpenAPI, Actuator or source). Other stacks need an OpenAPI spec or manual endpoints, and request bodies for POST routes are synthesized, not guaranteed correct.
- **Causes are suspected, not proven.** The tool labels likely causes as "Suspected".
- **Load and code checks only.** It does not yet run payment-flow checks, test the database with seeded data, or monitor an app after launch.
- Run history is kept in memory and is lost on restart.

## Roadmap

- Hosted deployment: both apps in one container, with an access code on the Run button
- Ownership verification (DNS or file) before testing any non-local target
- Discovery for Node/Next.js and other stacks
- A sandbox-only **money flow check** (double charges, missing webhooks, oversold stock)
- Database capacity checks: storage projection, indexes, connection limits
- An "Ask your report" Q&A grounded in the test evidence
- Fix, re-test and before/after comparison

## Team

<!-- Add team member names here -->

## License

<!-- Add a license if you want one -->
