package com.portalinstaller.data

import android.content.Context
import dadb.AdbKeyPair
import java.io.File

/**
 * This phone's ADB key pair, in filesDir. Never move or rename the files: Portals that approved this
 * phone would ask again. Backups leave them out (res/xml/backup_rules.xml, data_extraction_rules.xml).
 */
object AdbKeyPairProvider {
    internal const val PRIVATE_FILE = "adbkey"
    internal const val PUBLIC_FILE = "adbkey.pub"

    // Memoizat + sincronizat: connect() si connectUsb() pot cere cheia concurent
    // cu o pasa de discovery. Fara asta, doua ramuri „lipsa fisier” ar putea
    // genera/scrie aceleasi fisiere simultan -> cheie corupta. Generam exact o
    // data per proces.
    @Volatile
    private var cached: AdbKeyPair? = null

    fun getOrCreate(context: Context): AdbKeyPair {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: readOrCreate(context.filesDir).also { cached = it }
        }
    }

    /** One file without the other is useless, so either one missing makes a new pair of both. */
    internal fun readOrCreate(directory: File): AdbKeyPair {
        val privateKeyFile = File(directory, PRIVATE_FILE)
        val publicKeyFile = File(directory, PUBLIC_FILE)
        if (!privateKeyFile.exists() || !publicKeyFile.exists()) {
            AdbKeyPair.generate(privateKeyFile, publicKeyFile)
        }
        return AdbKeyPair.read(privateKeyFile, publicKeyFile)
    }
}
