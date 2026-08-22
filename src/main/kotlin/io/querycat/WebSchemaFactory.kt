package io.querycat

import org.apache.calcite.schema.Schema
import org.apache.calcite.schema.SchemaFactory
import org.apache.calcite.schema.SchemaPlus

/**
 * For use with a Calcite model file (`jdbc:calcite:model=...`):
 *
 * ```json
 * {"version": "1.0", "defaultSchema": "web",
 *  "schemas": [{"name": "web", "type": "custom",
 *               "factory": "io.querycat.WebSchemaFactory"}]}
 * ```
 *
 * Note: the plain Calcite connection does not apply querycat's SQL sugar;
 * write backtick table names and HAS_CLASS() explicitly, or use
 * `jdbc:querycat:` instead.
 */
class WebSchemaFactory : SchemaFactory {
  override fun create(
    parentSchema: SchemaPlus?,
    name: String,
    operand: Map<String, Any>?,
  ): Schema = WebSchema()
}
