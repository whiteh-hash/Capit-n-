package com.example.godseye

import java.io.File
import java.security.MessageDigest

/**
 * Lightweight, battery-friendly local JSON disk cache for spatial telemetry feeds.
 * Confines all cache files strictly inside [cacheDir] using SHA-256 hashed filenames.
 */
class SpatialDiskCache(private val cacheDir: File?) {
    init {
        runCatching { cacheDir?.mkdirs() }
    }

    fun readIfFresh(key: String, ttlMs: Long, nowMs: Long = System.currentTimeMillis()): String? {
        val dir = cacheDir ?: return null
        val file = resolveSafeFile(dir, key) ?: return null
        if (!file.exists()) return null
        val ageMs = nowMs - file.lastModified()
        if (ageMs < 0L || ageMs > ttlMs) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun write(key: String, payload: String) {
        val dir = cacheDir ?: return
        val file = resolveSafeFile(dir, key) ?: return
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "${file.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun resolveSafeFile(dir: File, key: String): File? {
        val hash = sha256Hex(key).take(32)
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        val candidate = runCatching { File(canonicalDir, "$hash.json").canonicalFile }.getOrNull() ?: return null
        val prefix = canonicalDir.path.trimEnd(File.separatorChar) + File.separatorChar
        return candidate.takeIf { it.path.startsWith(prefix) }
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) append("%02x".format(b))
        }
    }
}
