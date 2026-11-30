// Stand-in for Mihon's core-common helper the anime source API uses.
package mihon.core.common.extensions

import kotlinx.serialization.json.JsonObject

val JsonObject.Companion.EMPTY: JsonObject
    get() = JsonObject(emptyMap())
