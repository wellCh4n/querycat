package io.querycat

import org.apache.calcite.linq4j.tree.Expression
import org.apache.calcite.rel.type.RelProtoDataType
import org.apache.calcite.schema.Function
import org.apache.calcite.schema.Schema
import org.apache.calcite.schema.SchemaPlus
import org.apache.calcite.schema.SchemaVersion
import org.apache.calcite.schema.Schemas
import org.apache.calcite.schema.Table
import java.util.concurrent.ConcurrentHashMap

/**
 * A schema whose tables are web pages: any table name that looks like a URL
 * (http://, https:// or file:) resolves to a [PageTable] on demand.
 */
class WebSchema : Schema {

  private val cache = ConcurrentHashMap<String, Table>()

  /** Per-connection fetch settings, mutated by `SET` statements. */
  val options = FetchOptions()

  override fun getTable(name: String): Table? {
    if (!isUrl(name)) {
      return null
    }
    return cache.computeIfAbsent(name) { url -> PageTable(url, options) }
  }

  /** Fetches registered URL tables before Calcite scans them. */
  internal fun prefetch(names: Collection<String>) {
    val tasks = names.distinct().mapNotNull { name ->
      (getTable(name) as? PageTable)?.let { table -> { table.prefetch() } }
    }
    FetchScheduler.run(tasks, options.threads)
  }

  /** Applies the cache policy once before a statement starts loading pages. */
  internal fun beginQuery(names: Collection<String>) {
    val ttl = options.cacheTtlSeconds ?: return
    val now = System.nanoTime()
    names.distinct().forEach { name ->
      (getTable(name) as? PageTable)?.invalidateIfExpired(ttl, now)
    }
  }

  private fun isUrl(name: String): Boolean =
    name.startsWith("http://") || name.startsWith("https://") || name.startsWith("file:")

  /** Drops parsed documents while retaining table objects used by prepared plans. */
  fun clearCache() {
    cache.values.forEach { (it as? PageTable)?.invalidate() }
  }

  /** Invalidates one page so its next scan re-fetches it. */
  fun refresh(name: String) {
    (getTable(name) as? PageTable)?.invalidate()
  }

  override fun getTableNames(): Set<String> = cache.keys

  override fun getType(name: String): RelProtoDataType? = null

  override fun getTypeNames(): Set<String> = emptySet()

  override fun getFunctions(name: String): Collection<Function> = emptyList()

  override fun getFunctionNames(): Set<String> = emptySet()

  override fun getSubSchema(name: String): Schema? = null

  override fun getSubSchemaNames(): Set<String> = emptySet()

  override fun getExpression(parentSchema: SchemaPlus?, name: String): Expression =
    Schemas.subSchemaExpression(parentSchema, name, javaClass)

  override fun isMutable(): Boolean = false

  override fun snapshot(version: SchemaVersion): Schema = this
}
