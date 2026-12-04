package com.CannedF0xy.hideout.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.core.content.FileProvider
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BugReport {
    private const val CRASH_DIR = "crash"
    private const val CRASH_FILE = "last_crash.txt"
    private const val SHARE_DIR = "bug_reports"
    private const val DISCORD_PACKAGE = "com.discord"
    const val DISCORD_INVITE_URL = "https://discord.gg/Km7BdJUeJT"
    private const val MAX_LOG_LINES = 3000
    private const val DISCORD_MESSAGE_LIMIT = 1900
    private const val CLIP_LABEL = "HIDEOUT Bug Report"

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { saveCrash(appContext, thread, throwable) }
            if (previous != null) previous.uncaughtException(thread, throwable)
            else {
                Process.killProcess(Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun crashFile(context: Context): File = File(File(context.filesDir, CRASH_DIR), CRASH_FILE)

    private fun saveCrash(context: Context, thread: Thread, throwable: Throwable) {
        val writer = StringWriter()
        throwable.printStackTrace(PrintWriter(writer))
        val text = writer.toString()
        val file = crashFile(context)
        file.parentFile?.mkdirs()
        file.writeText(redact(text).take(200_000))
    }

    fun hasPendingCrash(context: Context): Boolean = crashFile(context).isFile

    fun pendingCrash(context: Context): String? = runCatching { crashFile(context).readText() }.getOrNull()

    fun clearPendingCrash(context: Context) {
        runCatching { crashFile(context).delete() }
    }

    fun buildReport(context: Context, userDescription: String, crash: String?, log: String): String = buildString {
        appendLine("[Description]")
        appendLine(userDescription.trim().ifBlank { "-" })
        appendLine()
        appendLine("[Crash]")
        appendLine(crash?.lineSequence()?.filterNot { it.startsWith("time:") || it.startsWith("thread:") }?.joinToString("\n")?.trim()?.ifBlank { null } ?: "-")
        appendLine()
        appendLine("[Errors / Warnings]")
        appendLine(log.trim().ifBlank { "-" })
    }.let(::redact)

    fun compactReport(context: Context, userDescription: String, crash: String?, log: String): String {
        val header = buildString {
            appendLine("**Description**")
            appendLine(userDescription.trim().ifBlank { "-" }.take(600))
        }
        val crashLines = crash?.lineSequence()
            ?.map { it.trimEnd() }
            ?.filter { it.isNotBlank() && !it.startsWith("time:") && !it.startsWith("thread:") }
            ?.toList()
            .orEmpty()
        val errorLines = log.lineSequence()
            .filter { it.isNotBlank() }
            .map { it.take(220) }
            .toList()

        fun block(title: String, lines: List<String>, budget: Int): String {
            val fence = "`".repeat(3)
            if (lines.isEmpty()) return "\n**$title**\n-\n"
            if (budget < 80) return ""
            val builder = StringBuilder("\n**$title**\n$fence\n")
            for (line in lines) {
                if (builder.length + line.length + 5 > budget) break
                builder.append(line.replace(fence, "'''")).append('\n')
            }
            builder.append(fence).append('\n')
            return builder.toString()
        }

        var remaining = DISCORD_MESSAGE_LIMIT - header.length
        val crashBlock = block("Crash", crashLines.take(25), minOf(remaining, 1100))
        remaining -= crashBlock.length
        val logBlock = block("Errors / Warnings", errorLines.takeLast(15), remaining)
        return redact(header + crashBlock + logBlock).trimEnd().take(DISCORD_MESSAGE_LIMIT)
    }

    fun copyToClipboard(context: Context, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
    }

    fun openDiscordServer(context: Context): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(DISCORD_INVITE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }

    fun writeReportFile(context: Context, report: String): File {
        val dir = File(context.cacheDir, SHARE_DIR)
        dir.mkdirs()
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val name = "hideout_bug_report_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".txt"
        return File(dir, name).apply { writeText(report) }
    }

    fun isDiscordInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getLaunchIntentForPackage(DISCORD_PACKAGE) != null
    }.getOrDefault(false)

    fun share(context: Context, report: String, summary: String, toDiscord: Boolean, chooserTitle: String): Boolean {
        val file = writeReportFile(context, report)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, summary)
            putExtra(Intent.EXTRA_SUBJECT, "HIDEOUT Bug Report")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (toDiscord) {
            val direct = Intent(intent).setPackage(DISCORD_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(direct)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        return try {
            context.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    private val knownNoise: List<(String) -> Boolean> = listOf(
        { line -> "hiddenapi:" in line && "/.studio/" in line },
        { line -> "Redefining intrinsic method" in line },
        { line -> "/Adreno-AppProfiles(" in line },
        { line -> "/VibratorInfo(" in line },
        { line -> "libpenguin.so" in line },
        { line -> "/Kumiho-" in line },
        { line -> "WireGuard/GoBackend" in line && "UAPIOpen" in line }
    )

    private fun isKnownNoise(line: String): Boolean = knownNoise.any { it(line) }

    private val logLevelRegex = Regex("""^\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+\s+([VDIWEF])/""")

    fun collectLog(): String = runCatching {
        val process = ProcessBuilder(
            "logcat", "-d", "-v", "time", "-t", MAX_LOG_LINES.toString(), "--pid=${Process.myPid()}", "*:W"
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        output.lineSequence()
            .filter { line -> logLevelRegex.find(line)?.groupValues?.get(1) in setOf("W", "E", "F") }
            .filterNot { line -> isKnownNoise(line) }
            .toList()
            .takeLast(150)
            .joinToString("\n")
    }.getOrDefault("")

    private val redactions: List<Pair<Regex, String>> = listOf(
        Regex("""(?i)(api_key|apikey|password|passwd|token|login|account|pubkey|privatekey)(["']?\s*[=:]\s*["']?)[^\s&"',;]+""") to "$1$2[REDACTED]",
        Regex("""(?i)(authorization:\s*)\S+(\s+\S+)?""") to "$1[REDACTED]",
        Regex("""(?i)(cookie:\s*).+""") to "$1[REDACTED]",
        Regex("""(?i)(cf_clearance=)[^;\s]+""") to "$1[REDACTED]",
        Regex("""\b\d{4}[\s-]?\d{4}[\s-]?\d{4}[\s-]?\d{4}\b""") to "[REDACTED-NUMBER]",
        Regex("""\b[A-Za-z0-9+/]{42,43}=""") to "[REDACTED-KEY]",
        Regex("""(?i)([?&](tags|search\[[a-z_]+\])=)[^&\s]+""") to "$1[REDACTED]",
        Regex("""(?i)(/(users|favorites)[/?][^\s]*)""") to "/[REDACTED]"
    )

    fun redact(text: String): String {
        var result = text
        for ((regex, replacement) in redactions) result = result.replace(regex, replacement)
        return result
    }
}
