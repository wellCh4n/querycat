# AGENTS.md

This file provides guidance to coding agents working with this repository.

## What this is

querycat queries web pages with SQL (Apache Calcite + jsoup, written in Kotlin). Every URL-shaped table name is a table with one row per HTML element: `pos, tag, id, class, name, text, href, src, html`.

```sql
SELECT tag, text FROM `https://www.baidu.com` WHERE class = 'mnav' LIMIT 5;
```

## Commands

```sh
mvn test                                   # all tests
mvn test -Dtest=SqlRewriterTest            # one test class
mvn test -Dtest='SqlRewriterTest#classInBecomesHasClassDisjunction'  # one test
mvn -DskipTests package                    # fat jar → target/querycat-0.1.0.jar (~30 MB)
./querycat "SELECT ..."                    # one-shot CLI (wraps java -jar)
./querycat                                 # interactive REPL, statements end with ';'
```

JDK 21 or newer is required. The CLI runs each statement on its own virtual
thread; JDBC remains synchronous.

`SET threads = N` controls the maximum number of pages prefetched concurrently
within one SQL statement (default 1). Fetch workers are virtual threads.

Parsed documents are cached per connection. `SET cache_ttl = N` applies expiry
at statement boundaries (`0` disables cross-statement reuse); `CLEAR CACHE`
and `REFRESH` invalidate all documents or one URL. Keep `PageTable` objects alive
when invalidating documents because prepared Calcite plans retain those table
instances.

If you hit `NoClassDefFoundError` for an anonymous/nested class after editing, run `mvn clean` — stale incremental output.

## Architecture: the SQL path

A query goes through three rewrite/resolution layers before Calcite executes it. Understanding these is the key to the codebase:

1. **`jdbc/QueryCatDriver`** (`jdbc:querycat:`) wraps a Calcite connection (`lex=JAVA`, `conformance=LENIENT`) in a `java.lang.reflect.Proxy` that intercepts every SQL-carrying JDBC method. It handles `SET key = value` session variables itself (regex, never reaches Calcite — Calcite has no session-variable store), and passes everything else to `SqlRewriter`.

2. **`SqlRewriter`** parses the statement with Calcite's parser and rewrites the AST: `class = 'x'` → `HAS_CLASS(class,'x')`, `class IN (...)` → OR-chain of `HAS_CLASS`, negations wrapped in NOT. This gives `class` CSS containment semantics at any nesting depth. All other columns keep plain SQL semantics — do not special-case them. Unparse uses a backtick dialect with `supportsCharSet()=false` so Chinese literals round-trip. Unparsable input is returned as-is so Calcite reports the real error.

3. **`WebSchema` / `PageTable`**: any table name starting with `http(s)://` or `file:` resolves dynamically to a `PageTable`, a `ProjectableFilterableTable`. A page is always fetched and parsed whole, but supported predicates and requested columns are pushed into the DOM scan; unsupported filters stay in Calcite. The parsed `Document` is cached per connection. **Critical Calcite gotcha**: Calcite snapshots the schema per query and resolves tables only from *enumerated* names (`SnapshotLookup` builds a name map from `getTableNames()`), so dynamic `getTable()` is never consulted at prepare time. The driver therefore pre-registers every URL it finds in the rewritten SQL (regex over backtick identifiers) before execution. If dynamic tables "aren't found", start here.

Other invariants tied to this setup:

- Calcite defaults to ISO-8859-1 literals; the driver's static init sets `saffron.default.charset=UTF-16LE` etc. **before** any Calcite class initializes. Chinese `WHERE text = '新闻'` depends on this.
- `HAS_CLASS` is registered as a UDF from `PageFunctions.hasClass` — it must remain a real static method (`object` + `@JvmStatic`) for Calcite's reflection to find it.
- Table names are backtick identifiers only (Calcite-native). Single/double-quoted FROM was deliberately removed — don't re-add it.
- `SET` clears the page cache (`WebSchema.clearCache()`) so new options take effect on re-fetch; otherwise a URL is fetched once per connection.

## Architecture: fetching/rendering

`PageFetcher` has two implementations selected by `SET render = 'http' | 'browser'` (`FetchOptions`, per-connection, mutable):

- `HttpFetcher` — jsoup, no JavaScript. HTTP-only session controls include
  `headers`, `cookies`, `max_body_size`, and `follow_redirects`.
- `ObscuraFetcher` — drives [Obscura](https://github.com/h4ckf0r0day/obscura) (lightweight Rust headless browser, real V8). Resolves the binary from `QUERYCAT_OBSCURA` / PATH / one-time GitHub download to `~/.querycat/obscura/`, starts `obscura serve` as a JVM-shared child process, and speaks CDP directly through `fetch/cdp/CdpClient` — a minimal hand-rolled client over the JDK's built-in WebSocket (deliberately no Playwright/Puppeteer; that dependency was removed to cut the jar from 220 MB to 30 MB — don't reintroduce it).
- CDP commands are one class per command under `fetch/cdp/command/<domain>/`, implementing `CdpCommand<R>` (method name + params + typed result parsing). To add browser capabilities, add a command class; the transport doesn't change.
- After `Page.loadEventFired`, `ObscuraFetcher` optionally waits for the CSS
  selector in `wait_for`, then polls `outerHTML` until stable (max 3 s) as a
  portable substitute for network-idle — CSR pages mutate the DOM after load.
- `Main` calls `exitProcess(0)` at the end deliberately: the Obscura child process/WebSocket threads otherwise keep the JVM alive.

## Kotlin/Calcite interop notes

- `import org.apache.calcite.sql.\`fun\`.SqlStdOperatorTable` — `fun` is a Kotlin keyword.
- pom declares `<sourceDirectory>src/main/kotlin</sourceDirectory>`; kotlin-maven-plugin does not pick up `src/main/kotlin` by default.
- JUnit `@TempDir`/static injection is unreliable in companion objects; tests create temp dirs manually with `@BeforeAll @JvmStatic`.

## Testing conventions

`SqlRewriterTest` asserts on rewritten SQL with backticks stripped (`bare()` helper). `QueryCatEndToEndTest` runs real queries through `jdbc:querycat:` against a `file://` HTML fixture — extend it for anything touching the driver, schema resolution, or SET handling; it needs no network. Browser rendering has no automated test (it downloads/executes the Obscura binary); verify manually with `SET render = 'browser'` against a page whose content is generated by JavaScript.
