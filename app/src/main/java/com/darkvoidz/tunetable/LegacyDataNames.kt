package com.darkvoidz.tunetable

import android.content.Context
import java.io.File

/**
 * Moves the app's saved data over from the names it was stored under before
 * TuneTable dropped BitChord's ("bitchord_settings.xml" becomes
 * "tunetable_settings.xml", and so on for every settings file, database and
 * cache folder), so an update keeps everything.
 *
 * Runs once, before anything opens those files: from
 * [TuneTableApplication.attachBaseContext], ahead of the content providers.
 *
 * Two files keep their old names on purpose. They are encrypted, and the
 * encryption is bound to the file's name — renamed, they could no longer be
 * read and every sign-in in them would be lost — so the code still opens them
 * by the old name. See [KEEP].
 */
internal object LegacyDataNames {

    private const val OLD = "bitchord"
    private const val NEW = "tunetable"

    /** Encrypted settings files that are still opened by their old names. */
    private val KEEP = listOf("bitchord_auth", "bitchord_sources")

    private const val DONE_MARKER = ".renamed_from_bitchord"

    fun migrate(base: Context) {
        runCatching {
            val dataDir = File(base.applicationInfo.dataDir)
            val marker = File(dataDir, DONE_MARKER)
            if (marker.exists()) return
            // Deepest first, so a folder is renamed after what is inside it.
            dataDir.walkBottomUp()
                .onEnter { dir -> !java.nio.file.Files.isSymbolicLink(dir.toPath()) }
                .filter { it != dataDir && it.name.contains(OLD) && KEEP.none { keep -> it.name.startsWith(keep) } }
                .toList()
                .forEach { file ->
                    val target = File(file.parentFile, file.name.replace(OLD, NEW))
                    if (!target.exists()) file.renameTo(target)
                }
            marker.createNewFile()
        }
    }
}
