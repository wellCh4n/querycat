# querycat 🐱

Query web pages with SQL. Powered by [Apache Calcite](https://calcite.apache.org/)
and [jsoup](https://jsoup.org/).

Any web page becomes a table: one row per HTML element, with columns
`pos, tag, id, class, name, text, href, src, html`. `pos` is the 1-based
document-order index (INTEGER); rows come back in document order by default
and `ORDER BY pos` works like any other column. The rest are VARCHAR, NULL
for absent attributes.

```sql
SELECT tag, text, href FROM `https://www.baidu.com` WHERE tag = 'a' LIMIT 8;
```

```
+-----+----------+----------------------------------------+
| tag | text     | href                                   |
+-----+----------+----------------------------------------+
| a   | 新闻     | http://news.baidu.com                  |
| a   | hao123   | https://www.hao123.com?src=from_pc     |
| ...
```

## Build

```sh
mvn package          # produces target/querycat-0.1.0.jar (executable fat jar)
```

## CLI usage

```sh
# one-shot (note: backticks must be escaped inside double quotes in the shell)
./querycat "SELECT tag, text FROM \`https://www.baidu.com\` WHERE class = 'mnav'"

# interactive REPL (statements end with ';', quit with 'exit;')
./querycat

# do not truncate long cells
./querycat --full "SELECT html FROM \`https://example.com\` WHERE tag = 'title'"
```

## JDBC usage

```java
Class.forName("io.querycat.jdbc.QueryCatDriver");
try (Connection conn = DriverManager.getConnection("jdbc:querycat:");
     Statement st = conn.createStatement();
     ResultSet rs = st.executeQuery(
         "SELECT tag, text FROM `https://www.baidu.com` WHERE class = 'aaa' OR id = 'bbb'")) {
  while (rs.next()) {
    System.out.println(rs.getString("tag") + " " + rs.getString("text"));
  }
}
```

Maven coordinates: `io.querycat:querycat:0.1.0` (available locally after
`mvn install`).

## Session variables

MySQL-style `SET` statements configure how pages are fetched (per connection,
usable over JDBC and in the REPL):

```sql
SET proxy = '127.0.0.1:7890';   -- HTTP proxy (host:port), '' or NULL to clear
SET useragent = 'curl/8.0';     -- request User-Agent
SET timeout = 30000;            -- fetch timeout in milliseconds
SET render = 'browser';         -- 'http' (default) | 'browser' | 'obscura'
```

Rendering modes:

- `http` (default): raw HTML via jsoup, no JavaScript — fastest, only sees
  server-rendered content.
- `browser`: renders the page in [Obscura](https://github.com/h4ckf0r0day/obscura),
  a lightweight Rust headless browser with real V8 and a CDP server
  (~50 MB single binary, far smaller than Chromium) — use for
  client-side-rendered (React/Vue/...) pages. The binary is resolved from
  the `QUERYCAT_OBSCURA` env var / `querycat.obscura.path` system property,
  then the PATH, and otherwise downloaded once from GitHub releases into
  `~/.querycat/obscura/`. querycat starts `obscura serve` as a child
  process and connects to it over CDP.

Changing a variable clears the page cache, so the next query re-fetches with
the new settings. Initial values can also be supplied via JVM system
properties `querycat.proxy`, `querycat.userAgent`, `querycat.timeout`,
`querycat.render`;
standard JVM proxy properties (`https.proxyHost` etc.) are honored too.

Note: `SET name = value` is not ISO-standard SQL and Calcite's engine has no
session-variable store; the statement is recognized by the querycat driver
itself, mirroring the MySQL convention.

## SQL semantics

- **Table names** are backtick-quoted identifiers (Calcite's native
  `lex=JAVA` quoting): `` FROM `https://...` ``. Local files are supported
  via `` FROM `file:///path/page.html` ``.
- **`class` uses CSS containment semantics**: `class = 'aaa'` matches
  multi-class elements like `class="aaa bbb"` (equivalent to jsoup
  `hasClass`); `class IN ('a','b')` means "has any of these classes";
  `class <> 'x'` / `NOT IN` are the negations. To match the raw attribute
  string instead, use `class LIKE '%aaa%'`, or call
  `has_class(class, 'aaa')` explicitly.
- **All other columns are plain SQL**: `id/tag/text/...` support the full
  standard syntax (`=`, `IN`, `LIKE`, `OR`, `ORDER BY`, `LIMIT`,
  `GROUP BY`, aggregates, JOIN, ...), executed by the Calcite engine.
- Column names are lowercase; string literals may contain non-Latin text
  (e.g. `WHERE text = '新闻'`).

### Examples

```sql
-- filter by class or id
SELECT * FROM `https://www.baidu.com` WHERE class = 'aaa' OR id = 'bbb';

-- IN
SELECT text FROM `https://www.baidu.com` WHERE class IN ('mnav', 's-top-left');

-- count elements per tag
SELECT tag, COUNT(*) FROM `https://www.baidu.com` GROUP BY tag ORDER BY 2 DESC;

-- join links across two pages
SELECT a.text, b.text
FROM `https://a.com` AS a JOIN `https://b.com` AS b ON a.href = b.href
WHERE a.tag = 'a' AND b.tag = 'a';
```

## Implementation notes

- `WebSchema` resolves URL-shaped table names dynamically into `PageTable`
  instances (fetched with jsoup, cached per connection).
- `SqlRewriter` parses the statement into an AST, rewrites equality/IN
  predicates on `class` into `HAS_CLASS(...)` (effective at any nesting
  depth inside AND/OR/NOT), and unparses the result for Calcite to execute.
- The `jdbc:querycat:` driver wraps a Calcite connection in a dynamic proxy
  that applies the rewrite transparently to every SQL-carrying JDBC method.
