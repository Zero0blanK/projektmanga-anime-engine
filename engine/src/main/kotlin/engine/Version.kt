package engine

/** This build's version, from its jar's manifest; "dev" when run from the build tree. */
val ENGINE_VERSION: String = object {}.javaClass.`package`?.implementationVersion ?: "dev"
