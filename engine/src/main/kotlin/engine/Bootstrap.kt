package engine

import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.createAppModule
import eu.kanade.tachiyomi.network.NetworkHelper
import org.koin.core.context.startKoin
import suwayomi.tachidesk.server.ApplicationDirs
import suwayomi.tachidesk.server.ServerConfig
import suwayomi.tachidesk.server.androidCompat
import suwayomi.tachidesk.server.serverModule
import suwayomi.tachidesk.server.settings.SettingsRegistry
import suwayomi.tachidesk.server.util.ConfigTypeRegistration
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.AndroidCompatInitializer
import xyz.nulldev.androidcompat.androidCompatModule
import xyz.nulldev.ts.config.CONFIG_PREFIX
import xyz.nulldev.ts.config.GlobalConfigManager
import xyz.nulldev.ts.config.configManagerModule
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.div

/**
 * Suwayomi's own start-up (as in its ApplicationTest), minus its database and web server:
 * the Android compatibility layer, config, and the network helper extensions use.
 * Extension preferences and caches live under [dataDir].
 */
fun bootstrapSuwayomi(dataDir: Path) {
    System.setProperty("$CONFIG_PREFIX.server.rootDir", (dataDir / "suwayomi").absolutePathString())
    SettingsRegistry.clear()
    ConfigTypeRegistration.registerCustomTypes()
    GlobalConfigManager.registerModule(ServerConfig.register { GlobalConfigManager.config })
    val dirs = ApplicationDirs()
    listOf(dirs.dataRoot, dirs.extensionsRoot, dirs.tempThumbnailCacheRoot).forEach { Path.of(it).createDirectories() }
    val app = App()
    startKoin { modules(createAppModule(app), androidCompatModule(), configManagerModule(), serverModule(dirs)) }
    AndroidCompatInitializer().init()
    androidCompat.startApp(app)
    Injekt.get<NetworkHelper>()
}
