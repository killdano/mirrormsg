// The Feedback screen for test (debug) builds: the shared Feedback tab from
// mirrorapps-kit (kit/, a git submodule), MirrorMsg's colours, and the two
// settings that belong to it (owner code, logs in bug reports). The app
// takes this module as debugImplementation only, so the Play build has none
// of it. Compose lives here, not in :app.
import java.util.Properties

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * The app's own log words, for the last check before a log leaves the phone
 * (MsgLogFilter): a word in a log line that isn't one of these is shaped
 * (letters to x, digits to 9). They're the words of the string literals in
 * the app's log calls (LogStore, Diag) and the kit's, collected from the
 * source at build time into assets/mirrormsg_log_words.txt. A word missing
 * here is only shaped, never sent as it is.
 */
abstract class LogWordsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val words = sortedSetOf<String>()
        for (f in sources.files.sortedBy { it.path }) {
            if (f.isFile && f.extension == "kt") scan(f.readText(), words)
        }
        val dir = outputDir.get().asFile
        dir.mkdirs()
        File(dir, "mirrormsg_log_words.txt").writeText(words.joinToString("\n", postfix = "\n"))
        logger.lifecycle("Log words: ${words.size}")
    }

    private val call = Regex("""\b(?:LogStore|Diag|log)\s*\.\s*(?:d|i|w|e|event)\s*\(""")
    private val tag = Regex("""\bTAG\w*\s*=\s*"([^"\\$]*)"""")
    private val word = Regex("""[\p{L}\p{N}_]+""")

    private fun scan(src: String, words: MutableSet<String>) {
        for (m in tag.findAll(src)) add(m.groupValues[1], words)
        for (m in call.findAll(src)) {
            val open = m.range.last
            val close = matching(src, open)
            if (close > open) literals(src.substring(open + 1, close), words)
        }
    }

    private fun add(text: String, words: MutableSet<String>) {
        for (w in word.findAll(text)) if (w.value.length <= 40) words += w.value.lowercase()
    }

    /** The plain text of every string literal in [s], templates' own literals included. */
    private fun literals(s: String, words: MutableSet<String>) {
        var i = 0
        while (i < s.length) {
            if (s[i] != '"') { i++; continue }
            val raw = s.startsWith("\"\"\"", i)
            var j = i + if (raw) 3 else 1
            val text = StringBuilder()
            while (j < s.length) {
                val c = s[j]
                if (!raw && c == '\\') { text.append(' '); j += 2; continue }
                if (c == '$' && j + 1 < s.length && s[j + 1] == '{') {
                    val close = matching(s, j + 1)
                    if (close < 0) { j = s.length; break }
                    literals(s.substring(j + 2, close), words)
                    text.append(' ')
                    j = close + 1
                    continue
                }
                if (c == '$' && j + 1 < s.length && (s[j + 1].isLetter() || s[j + 1] == '_')) {
                    j++
                    while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '_')) j++
                    text.append(' ')
                    continue
                }
                if (raw && s.startsWith("\"\"\"", j)) { j += 3; break }
                if (!raw && (c == '"' || c == '\n')) { j++; break }
                text.append(c)
                j++
            }
            add(text.toString(), words)
            i = j
        }
    }

    /** Index of the bracket closing the one at [open] (strings skipped), or -1. */
    private fun matching(s: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < s.length) {
            val c = s[i]
            if (c == '"') {
                val raw = s.startsWith("\"\"\"", i)
                i += if (raw) 3 else 1
                while (i < s.length) {
                    if (!raw && s[i] == '\\') { i += 2; continue }
                    if (s[i] == '$' && i + 1 < s.length && s[i + 1] == '{') {
                        val e = matching(s, i + 1)
                        i = if (e < 0) s.length else e + 1
                        continue
                    }
                    if (raw && s.startsWith("\"\"\"", i)) { i += 3; break }
                    if (!raw && (s[i] == '"' || s[i] == '\n')) { i++; break }
                    i++
                }
                continue
            }
            if (c == '\'') {
                // A char literal: '"', '(', '\''.
                val end = s.indexOf('\'', i + if (i + 1 < s.length && s[i + 1] == '\\') 3 else 2)
                if (end in (i + 1)..(i + 8)) { i = end + 1; continue }
            }
            if (c == '(' || c == '[' || c == '{') depth++
            if (c == ')' || c == ']' || c == '}') {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }
}

// The app's own source, the kit's, this module's, and the extra sources the
// app's build reads (mirrormsg.media in local.properties, app/build.gradle.kts).
val extraLogSources: File? = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}.getProperty("mirrormsg.media")?.let { file(it) }?.takeIf { it.isDirectory }

val logWords = tasks.register<LogWordsTask>("generateLogWords") {
    sources.from(
        rootProject.fileTree("app/src") { include("main/**/*.kt", "base/**/*.kt", "debug/**/*.kt") },
        fileTree("src/main") { include("**/*.kt") },
        rootProject.fileTree("kit") { include("kit/src/main/**/*.kt", "updater/src/main/**/*.kt") },
    )
    extraLogSources?.let { sources.from(fileTree(it) { include("**/*.kt") }) }
    outputDir.set(layout.buildDirectory.dir("generated/logWords"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(logWords, LogWordsTask::outputDir)
    }
}

android {
    namespace = "com.dano.mirrormsg.feedback"

    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // KitHost, KitLog, BundleContributor and LogsMode are part of this
    // module's API: the app's debug glue implements them.
    api(project(":kit"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // The diagnostic logs' upload check (ChunkGate) sits on the kit's HTTP client.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in unit tests; this is the real one.
    testImplementation("org.json:json:20231013")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
