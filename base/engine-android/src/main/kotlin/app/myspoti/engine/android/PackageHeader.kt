package app.myspoti.engine.android

/** Ignore a package identifier even when duplicate XRW fields have been joined. */
internal fun isAppPackageHeader(name: String, value: String, packageName: String): Boolean =
    name.trim().equals("X-Requested-With", true) &&
        value.split(',').any { it.trim().equals(packageName, true) }
