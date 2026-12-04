package com.CannedF0xy.hideout.vpn

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.result.contract.ActivityResultContract
import com.wireguard.config.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

class PickConfigFileContract : ActivityResultContract<String, Uri?>() {
    override fun createIntent(context: Context, input: String): Intent =
        Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input)

    @Suppress("DEPRECATION")
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        intent.data?.let { return it }
        val clip = intent.clipData
        if (clip != null && clip.itemCount > 0) clip.getItemAt(0).uri?.let { return it }
        val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
        return stream
    }
}

sealed class ConfigReadResult {
    data class Success(val text: String, val config: Config) : ConfigReadResult()
    object CannotOpen : ConfigReadResult()
    object TooLarge : ConfigReadResult()
    object NotWireGuard : ConfigReadResult()
    object NoConfInZip : ConfigReadResult()
    data class ParseError(val detail: String?) : ConfigReadResult()
}

object WireGuardConfigReader {
    private const val MAX_BYTES = 2 * 1024 * 1024

    private val unsupportedKeys = setOf(
        "postup", "postdown", "preup", "predown", "table", "saveconfig", "fwmark"
    )

    private val invisibleChars = Regex("[\\u200B\\u200C\\u200D\\u2060\\uFEFF\\u00AD]")

    fun read(context: Context, uri: Uri): ConfigReadResult {
        val bytes = try {
            openStream(context.contentResolver, uri)?.use { readLimited(it) } ?: return ConfigReadResult.CannotOpen
        } catch (e: TooLargeException) {
            return ConfigReadResult.TooLarge
        } catch (e: Exception) {
            return ConfigReadResult.CannotOpen
        }

        val payload = if (isZip(bytes)) {
            extractConfFromZip(bytes) ?: return ConfigReadResult.NoConfInZip
        } else bytes

        val text = sanitize(decode(payload))
        if (!Regex("""(?im)^\s*\[interface\]\s*$""").containsMatchIn(text)) return ConfigReadResult.NotWireGuard

        return try {
            val config = Config.parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
            ConfigReadResult.Success(text, config)
        } catch (e: Exception) {
            ConfigReadResult.ParseError(e.localizedMessage ?: e.javaClass.simpleName)
        }
    }

    private fun openStream(resolver: ContentResolver, uri: Uri): InputStream? {
        val primary = runCatching { resolver.openInputStream(uri) }.getOrNull()
        if (primary != null) return primary
        if (uri.scheme.equals(ContentResolver.SCHEME_FILE, ignoreCase = true) || uri.scheme == null) {
            val path = uri.path ?: return null
            val file = File(path)
            if (file.isFile && file.canRead()) return file.inputStream()
        }
        return null
    }

    private class TooLargeException : Exception()

    private fun readLimited(input: InputStream): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            total += read
            if (total > MAX_BYTES) throw TooLargeException()
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray()
    }

    private fun isZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()

    private fun extractConfFromZip(bytes: ByteArray): ByteArray? = runCatching {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var fallback: ByteArray? = null
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.substringAfterLast('/')
                if (name.startsWith(".") || entry.name.startsWith("__MACOSX")) continue
                val data = readLimited(zip)
                if (name.endsWith(".conf", ignoreCase = true)) return@runCatching data
                if (fallback == null && Regex("""(?im)^\s*\[interface\]""").containsMatchIn(decode(data))) fallback = data
            }
            fallback
        }
    }.getOrNull()

    private fun decode(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        if (bytes.size >= 4) {
            val sample = bytes.take(minOf(bytes.size, 512))
            val evenZeros = sample.filterIndexed { i, b -> i % 2 == 0 && b == 0.toByte() }.size
            val oddZeros = sample.filterIndexed { i, b -> i % 2 == 1 && b == 0.toByte() }.size
            val half = sample.size / 2
            if (oddZeros > half / 2 && evenZeros < half / 8) return String(bytes, Charsets.UTF_16LE)
            if (evenZeros > half / 2 && oddZeros < half / 8) return String(bytes, Charsets.UTF_16BE)
        }
        return String(bytes, Charsets.UTF_8)
    }

    fun sanitize(raw: String): String {
        val lines = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(invisibleChars, "")
            .replace(' ', ' ')
            .replace('　', ' ')
            .replace('＝', '=')
            .split('\n')
        return lines.filter { line ->
            val key = line.substringBefore('=', "").trim().lowercase()
            key !in unsupportedKeys
        }.joinToString("\n") { it.trimEnd() }.trim()
    }
}
