package com.jarvis.assistant

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backs up everything Jarvis remembers (settings, API keys, memory, routines, scheduled tasks, workout log, learned wake word) into one
 * file protected by a password, and puts it back on another phone. Downloaded models are not included (they download again), and
 * neither is the saved unlock PIN, which is tied to the phone's own secure storage: enter it again on the new phone.
 */
object BackupManager {
    private val MAGIC = "JVB1".toByteArray()
    private val SKIP_PREFS = setOf("crash", "jarvis_secret_store")
    private const val ITERATIONS = 120_000

    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password, salt, ITERATIONS, 256)).encoded
        return SecretKeySpec(raw, "AES")
    }

    fun create(context: Context, password: CharArray): ByteArray {
        val root = File(context.applicationInfo.dataDir)
        val zipped = ByteArrayOutputStream()
        ZipOutputStream(zipped).use { zip ->
            fun add(dir: String, filter: (File) -> Boolean) {
                File(root, dir).listFiles()?.filter { it.isFile && filter(it) }?.forEach { f ->
                    zip.putNextEntry(ZipEntry("$dir/${f.name}")); zip.write(f.readBytes()); zip.closeEntry()
                }
            }
            add("shared_prefs") { it.name.endsWith(".xml") && it.name.removeSuffix(".xml") !in SKIP_PREFS }
            add("databases") { !it.name.endsWith("-journal") }
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
        return MAGIC + salt + iv + cipher.doFinal(zipped.toByteArray())
    }

    /** Puts the backup back. Returns how many files were restored; throws if the password is wrong or the file isn't a Jarvis backup. */
    fun restore(context: Context, data: ByteArray, password: CharArray): Int {
        require(data.size > 32 && data.copyOfRange(0, 4).contentEquals(MAGIC)) { "This is not a Jarvis backup file." }
        val salt = data.copyOfRange(4, 20)
        val iv = data.copyOfRange(20, 32)
        val plain = try {
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }.doFinal(data, 32, data.size - 32)
        } catch (e: Exception) {
            throw IllegalArgumentException("Wrong password.")
        }
        val root = File(context.applicationInfo.dataDir)
        var count = 0
        ZipInputStream(ByteArrayInputStream(plain)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val parts = entry.name.split('/')
                if (parts.size != 2 || parts[0] !in setOf("shared_prefs", "databases") || parts[1].contains("..") || parts[1].isEmpty()) continue
                val target = File(File(root, parts[0]).apply { mkdirs() }, parts[1])
                target.writeBytes(zip.readBytes())
                count++
            }
        }
        return count
    }
}
