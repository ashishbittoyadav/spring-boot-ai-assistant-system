# spring-boot-ai-assistant-system

## postgresql is running in the docker to check tables or any query run

``
  docker exec -it ai-postgres psql -U postgres -d ai_assistant
``

### ai-postgres data base name
### ai-assistant table name

## To test the alert use below command

``
while true; do curl -s http://localhost:8080/actuator/health > /dev/null; sleep 0.1; done
``

## added alert to share via email
### created `alertmanager.yml` 
#### email and used `appPassword` which is stored in the environment variable `APP_PASSWORD_FOR_AI_SPRING_BOOT`
### update `docker-compose.yml`

### alert webhook added 
#### now the alerts right now i have implemented only HighRequestRate rule in the alert-rules.yml file is added/inserted in the alerts table and also analyse the root cause via AI.


-----
-----------
--------
-----

# What We Did, Why, and What It Means — Full Concept Guide

This covers every change made to your `ai-assistant` project, in the order we made them, with the *concept* behind each one explained properly — not just "do this."

---

## 1. Migrating from raw `RestTemplate` calls to Spring AI

### What changed

**Before:**
```java
Map<String,Object> request = new HashMap<>();
request.put("model","llama3");
request.put("prompt", context.toString());
request.put("stream", false);
Map apiResponse = restTemplate.postForObject(url, request, Map.class);
String response = apiResponse.get("response").toString();
```

**After:**
```java
String response = chatClient.prompt()
    .user(question)
    .advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, sessionId))
    .call()
    .content();
```

### The concept: what is Spring AI actually doing for you?

Spring AI is an **abstraction layer** over LLM providers (Ollama, OpenAI, Anthropic, etc.). Before it, you were doing everything LLM frameworks normally handle for you, by hand:

- Building the JSON request body manually
- Knowing Ollama's exact API shape (`/api/generate` vs `/api/chat`, field names like `prompt`, `stream`)
- Parsing the raw response by hand (`apiResponse.get("response")`)
- Building conversation context yourself by string-concatenating `"User:...\nAI:...\n"`

**Why this matters:** that string-concatenation approach works, but it's fragile and provider-specific. If you switched from Ollama to OpenAI later, you'd rewrite all of it — different endpoint, different JSON shape, different response format. Spring AI's `ChatClient` gives you one consistent Java API (`prompt().user(...).call().content()`) that works the same way regardless of which model provider sits underneath. Swapping providers becomes a dependency + config change, not a rewrite.

**The trade-off:** you gain portability and less boilerplate, but you give up some low-level control. If Ollama has a provider-specific feature Spring AI hasn't wrapped yet, you'd need to drop back to raw HTTP for that one case (this is exactly why `analyzeAlert` and `askAI` are both fine to use `ChatClient` — neither needed anything Ollama-specific beyond what Spring AI exposes).

### Benefit summary
| Old way | New way | Benefit |
|---|---|---|
| Hand-built JSON request | `chatClient.prompt().user(...)` | Less code, type-safe, provider-agnostic |
| Manual `Map` response parsing | `.content()` returns a `String` directly | No casting, no null-checking raw maps |
| String-concatenated history | `Message` objects (`UserMessage`, `AssistantMessage`) | Structured conversation format the model is trained to expect |

---

## 2. The BOM (Bill of Materials) pattern

### What we added
```groovy
ext {
    set('springAiVersion', '1.0.9')
}

dependencyManagement {
    imports {
        mavenBom "org.springframework.ai:spring-ai-bom:${springAiVersion}"
    }
}
```

### The concept

A **BOM** is a special kind of dependency that contains no actual code — it's just a list of "if you use artifact X, use version Y" rules. Spring AI ships dozens of artifacts (`spring-ai-ollama`, `spring-ai-openai`, `spring-ai-client-chat`, `spring-ai-starter-model-ollama`, etc.), and they all need to be on *compatible* versions with each other. Without a BOM, you'd have to manually pin every single one of these to a matching version yourself, and a mismatch (e.g. `spring-ai-client-chat:1.0.9` paired with `spring-ai-ollama:1.1.2`) can cause subtle runtime errors that are hard to trace.

With the BOM imported, you just write:
```groovy
implementation 'org.springframework.ai:spring-ai-starter-model-ollama'
```
with **no version number** — Gradle looks up the right version from the BOM automatically.

**Why this matters for you specifically:** we discovered partway through that Spring AI's version lines track Spring Boot's major version — Spring AI 2.0.x requires Spring Boot 4.0, but you're on Boot 3.3.5, so you needed the Spring AI 1.x line (we used 1.0.9). Getting this BOM/version alignment wrong is one of the most common Spring AI setup failures — the symptom is usually a `NoSuchMethodError` or `ClassNotFoundException` at runtime, not a clear "version mismatch" message, which makes it nasty to debug after the fact. The BOM is what prevents you from accidentally getting into that state.

---

## 3. `ChatClient` — the central abstraction

### What we built
```java
@Bean
public ChatClient chatClient(OllamaChatModel chatModel, ChatMemory chatMemory) {
    return ChatClient.builder(chatModel)
            .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
            .build();
}
```

### The concept

`ChatClient` is Spring AI's fluent, builder-style API for talking to any chat model. Think of it like `RestTemplate` or `WebClient`, but purpose-built for LLM conversations. It's built once as a Spring bean (so it's created with its configuration — the model, the default advisors — a single time at startup) and then reused across every request via dependency injection.

The `.prompt().user(...).call().content()` chain reads almost like English:
- `.prompt()` — start building a request
- `.user(question)` — add the user's message
- `.advisors(...)` — attach cross-cutting behavior (memory, in your case)
- `.call()` — execute synchronously
- `.content()` — extract just the text response

There's also `.stream()` instead of `.call()`, which returns a `Flux<String>` for token-by-token streaming — useful if you ever want the frontend to show the response appearing word-by-word like ChatGPT does, instead of waiting for the full answer.

### Where `OllamaChatModel` comes from

You never wrote this bean yourself — it's **auto-configured** by the `spring-ai-starter-model-ollama` dependency, reading its settings from `application.properties`:
```properties
spring.ai.ollama.base-url=http://host.docker.internal:11434
spring.ai.ollama.chat.options.model=llama3
spring.ai.ollama.chat.options.temperature=0.7
```
This is Spring Boot's broader **auto-configuration** philosophy: a dependency on the classpath, combined with matching properties, silently wires up beans for you. You only write a bean manually (like `ChatClientConfig`) when you need to customize wiring beyond what auto-configuration does alone — in your case, attaching the memory advisor.

---

## 4. `ChatMemory` and the Advisor pattern

### What we built
```java
@Component
public class ChatMemoryAdapter implements ChatMemory {
    @Override
    public void add(String conversationId, List<Message> messages) { /* no-op, see below */ }

    @Override
    public List<Message> get(String conversationId) {
        List<QueryHistory> history = queryRepository.findBySessionIdOrderByCreatedAtAsc(conversationId);
        // ...convert to Message objects
    }

    @Override
    public void clear(String conversationId) { /* not wired yet */ }
}
```

### The concept: Advisors are middleware

An **Advisor** in Spring AI is conceptually identical to middleware in a web framework (like a servlet filter, or Express.js middleware) — it wraps around the actual model call and can inject behavior *before* and *after* it, without your business code needing to know it's happening.

`MessageChatMemoryAdvisor` specifically does this:
1. **Before** the call: fetches prior conversation turns via `ChatMemory.get(conversationId)` and prepends them to the prompt as proper `Message` objects
2. **Lets the call happen** (now with full context attached)
3. **After** the call: would normally call `ChatMemory.add(...)` to persist the new turn — except you made `add()` a no-op

### Why `add()` is a no-op — and what this teaches about adapting frameworks to existing systems

This is one of the more important lessons in the whole migration. Spring AI's `ChatMemory` interface expects you to store conversation turns as generic `Message` objects. But your `QueryHistory` table has a specific shape — one row per turn, with `question`, `response`, `sessionId`, `createdAt` as separate columns, which is *also* what your `/ai/history` endpoint already returns to the frontend.

If you let `MessageChatMemoryAdvisor` call `add()` after every response *and* kept your own `queryRepository.save(...)` line in `askAI`, you'd be writing the same conversation turn to the database **twice**, in two different code paths, possibly with two different shapes. That's a recipe for duplicate or inconsistent data.

The fix: let the advisor only **read** (via `get()`), and keep your own explicit `save()` call as the single source of truth for **writing**. This is a common pattern when adopting a new framework into a codebase that already has its own persistence logic — you don't have to use 100% of what the framework offers; you adapt the pieces that fit and bypass the ones that would conflict with what you already have working.

### Benefit of this whole pattern

Without the advisor, you'd be back to manually looping through history and concatenating strings every single time you want context-aware responses — exactly what your original `askAI` did. The advisor pattern means **any** future code that builds a `ChatClient` call automatically gets memory behavior for free, just by being in the same Spring context — you don't have to remember to wire it in by hand each time.

---

## 5. Gradle's two jars: `bootJar` vs `jar`

### What happened
Your Dockerfile:
```dockerfile
COPY build/libs/*.jar app.jar
```
failed with `no main manifest attribute` because the wildcard matched **two** jars in `build/libs/`:
- `ai_assistant-0.0.1-SNAPSHOT.jar` — bootable, runnable
- `ai_assistant-0.0.1-SNAPSHOT-plain.jar` — not runnable on its own

### The concept

The Spring Boot Gradle plugin produces two artifacts by default:

| Jar | Task that builds it | Contains | Runnable with `java -jar`? |
|---|---|---|---|
| Plain jar | `jar` (Gradle's built-in task) | Just your compiled classes | ❌ No — no manifest, no dependencies bundled |
| Bootable/"fat" jar | `bootJar` (Spring Boot plugin task) | Your classes **+ all dependencies** + a manifest declaring the main class | ✅ Yes |

A `.jar` file's **manifest** (`META-INF/MANIFEST.MF`) is a small text file inside the jar that tells the JVM things like "here's the class with `public static void main(...)`, run that." The plain jar doesn't get one written for it by default in this setup, since it isn't meant to be run standalone — it's normally just an intermediate artifact.

**Why both exist:** the plain jar is occasionally useful if another project wants to depend on *just your code* without pulling in every dependency you bundled (e.g., a test harness). For a deployable application, you almost always want the bootable jar.

**The fix we applied** — disable the plain jar entirely, since you never need it:
```groovy
tasks.named('jar') {
    enabled = false
}
```
This makes the wildcard `COPY build/libs/*.jar` always safe, since only one jar will ever exist in that folder.

---

## 6. Docker fundamentals: image vs container, build vs run

### The concept you hit directly

> `Unable to find image 'app:latest' locally... pull access denied`

This happened because of a fundamental Docker distinction:

- **Image** = a frozen, built snapshot of your application + its OS layer + dependencies. Built once via `docker build`.
- **Container** = a *running instance* of an image. Created via `docker run` (or `docker compose up`).

`docker run app` tries to **run a container** from an image named `app`. If that image doesn't exist locally yet (because you never ran `docker build`), Docker assumes you must mean a *public* image on Docker Hub with that name, tries to pull it, and fails since no such public image exists under that name.

**The fix discipline:**
```bash
docker build -t app .     # 1. Build the image first
docker run -p 8080:8080 app   # 2. THEN run a container from it
```

### Port mapping — why `-p 8080:8080` matters

Inside a container, your Spring Boot app binds to port 8080 — but that's port 8080 **inside an isolated network namespace**, invisible to your Mac unless you explicitly forward it. `-p HOST_PORT:CONTAINER_PORT` tells Docker "take traffic hitting my Mac's port 8080, and forward it into the container's port 8080." Without it, the app is running perfectly fine — Postman just has nothing on your actual machine to connect to, hence `ECONNREFUSED`.

---

## 7. Docker networking: `localhost` means something different inside a container

### The big one — this caused most of our debugging

This was the single most repeated root cause across this whole conversation, appearing as:
```
Connection refused: http://localhost:11434/api/chat
```

### The concept

`localhost` (or `127.0.0.1`) always means **"this same machine/network namespace,"** never a fixed physical address. The critical insight: **a Docker container is its own isolated machine, networking-wise.** When code running *inside* the `ai-backend` container says `localhost:11434`, it's asking "is anything listening on port 11434 **inside this container**?" — and since Ollama runs on your actual Mac, not inside that container, the answer is always no.

This is true regardless of whether Ollama itself is reachable from your Mac, or from other containers, or from anywhere else — `localhost` inside a container is a closed loop back to that container alone.

### The fix: `host.docker.internal`

Docker Desktop (Mac/Windows) provides a special DNS name, `host.docker.internal`, that resolves to "the actual host machine" from inside any container. This is **not** standard Docker behavior on Linux hosts (where you'd typically use the host's real network IP or `--network host` instead) — it's a Docker Desktop convenience specifically for Mac/Windows where containers run inside a lightweight VM.

```properties
spring.ai.ollama.base-url=http://host.docker.internal:11434
```

We verified this worked with:
```bash
docker compose exec springboot curl http://host.docker.internal:11434
# → "Ollama is running"
```

### The related concept: Docker Compose service names as hostnames

Your `docker-compose.yml` defines services like `postgres` and `ollama`. Inside Compose's auto-created network, **the service name itself becomes a resolvable hostname** for other containers on the same network. That's why your datasource URL correctly uses:
```properties
spring.datasource.url=jdbc:postgresql://postgres:5432/ai_assistant
```
— `postgres` resolves to the Postgres container's internal IP, automatically, because Compose wires up DNS for you within the network it creates.

This is *also* why we removed/bypassed an actual Ollama container in your compose file — since you wanted to use **your host's** Ollama installation (with models already downloaded) rather than a second, empty one inside Docker, the service-name-as-hostname trick doesn't apply; you need `host.docker.internal` instead, specifically because the thing you're reaching lives outside the Compose network entirely.

| You want to reach... | From inside a container, use... |
|---|---|
| Another container in the same `docker-compose.yml` | The service name (e.g. `postgres`, `ollama`) |
| Something running on your actual host machine (Mac) | `host.docker.internal` |
| The container's own internals | `localhost` (rarely what you want) |

---

## 8. Docker build caching — why "I edited the file but it's still broken" happens

### What happened
We changed `application.yml`/`.properties`, ran `docker compose up`, and the **old** config was still active.

### The concept

Docker builds images in **layers**, and caches each layer based on whether its inputs changed. A `Dockerfile` like:
```dockerfile
FROM eclipse-temurin:17-jdk
WORKDIR /app
COPY build/libs/ai_assistant-0.0.1-SNAPSHOT.jar app.jar
ENTRYPOINT ["java","-jar","app.jar"]
```
caches the `COPY` step based on the **content hash of the file being copied**. If you edit your Java/config source but **forget to rebuild the jar** (`./gradlew clean bootJar`) before `docker build`, the jar file on disk is byte-for-byte identical to before — so Docker correctly (from its perspective) decides nothing changed, reuses the cached layer, and your new code never makes it in.

**The full correct sequence, every time you change code or config:**
```bash
./gradlew clean bootJar              # 1. Rebuild the jar with your new code
docker compose build --no-cache springboot   # 2. Force Docker to recopy it
docker compose up                    # 3. Run it
```
`--no-cache` is a sledgehammer (it ignores caching entirely, even where it'd be safe), but it's the reliable way to rule out "stale cache" as a variable while debugging. Once things are stable, you'd normally drop `--no-cache` for faster day-to-day rebuilds, since Docker's caching is usually correct — it just requires you to actually regenerate the jar first.

---

## 9. The "phantom file" lesson: `application.yml` vs `application.properties`

### What happened

We spent significant effort editing `application.yml` with the correct `host.docker.internal` setting — and it did nothing, because your project actually uses `application.properties`. Spring Boot happily supports **either** format, but it only reads whichever file(s) actually exist on your classpath. An `application.yml` that you create but that Gradle never packages (or that exists in the wrong directory) is invisible to Spring Boot — no error, no warning, it's just silently never read.

### The concept: Spring Boot's configuration loading

Spring Boot looks for `application.properties` *and* `application.yml` in `src/main/resources` (among other locations) completely automatically, no annotation needed. If **both** exist, Spring Boot merges them — and when the same property is defined in both, the precedence rules (file order, profiles, etc.) decide the winner. This is exactly the kind of "split-brain config" situation that's hard to debug, because the file you're looking at and editing might not be the one actually in effect.

**The lesson:** always confirm which config file(s) actually exist before debugging configuration values:
```bash
find src/main/resources -name "application*"
```
And when in doubt about what's *actually* in the running artifact (not just on your disk), inspect the built jar directly:
```bash
docker compose exec springboot sh -c "cd /app && jar xf app.jar BOOT-INF/classes/application.properties && cat BOOT-INF/classes/application.properties"
```
This second command is a generally useful debugging technique: trust what's *inside the running artifact*, not what you believe is on disk — they can diverge for all the reasons above (forgot to save, forgot to rebuild, wrong file, build cache).

---

## 10. Reading a Java stack trace properly (the meta-skill)

We went back and forth several times because partial stack traces were pasted. This is worth understanding properly since it'll save you time on every future bug.

### The concept

A Java exception with `Caused by:` is a **chain**. Each exception wrapped the one before it, usually because a lower-level library doesn't want to leak its internal exception type, so it catches it and re-throws something more meaningful at its own layer. Example from your logs:

```
org.springframework.web.client.ResourceAccessException: I/O error on POST request for "http://localhost:11434/api/chat": Connection refused
  ...
Caused by: java.net.ConnectException: Connection refused
  at java.base/sun.nio.ch.Net.connect0(Native Method)
  ...
```

- The **outer** exception (`ResourceAccessException`) is Spring's wrapper — it tells you *what Spring was trying to do* (a POST to that URL) when things broke.
- The **`Caused by:`** (`ConnectException`) is the *actual, original* failure from deep inside Java's networking code — "nothing was listening at that address."

**The rule of thumb:** the deepest/last `Caused by:` in the chain is almost always the true root cause. The outer wrappers tell you the *context* (which layer of your app was affected), but the innermost exception tells you the *mechanism* (why it actually failed).

This is also why `docker compose logs --tail=100` kept cutting off the part we needed — stack traces can be 80-100+ lines long by themselves (all those `at org.springframework...` lines), so a small `--tail` window can show you only the *bottom* of one exception (the common Spring/AOP/Tomcat plumbing, which is nearly identical across every different bug) while missing the *top* (the exception class name and message, which is unique to each bug and is the part that actually matters).

**Better techniques we used:**
```bash
docker compose logs springboot --since 1m | grep -A 3 "Caused by\|ERROR"
```
`grep -A 3` prints the matching line plus the next 3 lines — enough to catch the exception type and message without scrolling through hundreds of irrelevant stack frames.

---

## Quick reference: the full correct workflow going forward

Whenever you change Java code **or** `application.properties`:
```bash
docker compose down
./gradlew clean bootJar
docker compose build --no-cache springboot
docker compose up
```

Whenever something fails and you need the real error:
```bash
docker compose logs springboot --since 2m | grep -A 5 "Caused by\|ERROR"
```

Whenever you're not sure what config is actually running inside the container:
```bash
docker compose exec springboot sh -c "cd /app && jar xf app.jar BOOT-INF/classes/application.properties && cat BOOT-INF/classes/application.properties"
```

Whenever you add a new Spring AI feature, remember the chain of responsibility:
```
Your code (AIService)
   → ChatClient (fluent API, one consistent interface)
      → Advisors (cross-cutting behavior, e.g. MessageChatMemoryAdvisor)
         → ChatMemory (your adapter, reads from QueryRepository)
      → OllamaChatModel (auto-configured from application.properties)
         → Ollama server (host.docker.internal:11434, your Mac's actual Ollama)
```