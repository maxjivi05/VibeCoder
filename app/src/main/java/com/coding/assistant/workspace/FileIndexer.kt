package com.coding.assistant.workspace

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files

data class FileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0,
    val extension: String = "",
    val docUri: Uri? = null,
)

data class WorkspaceProject(
    val rootPath: String,
    val rootUri: Uri? = null,
    val files: List<FileEntry> = emptyList(),
    val totalSizeBytes: Long = 0,
    val fileCount: Int = 0,
    val languageBreakdown: Map<String, Int> = emptyMap(),
) {
    val key: String get() = rootUri?.toString() ?: rootPath
}

class FileIndexer(private val context: Context?) {
    companion object {
        private val ASSET_EXTENSIONS = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "svg", "heic", "psd", "mp3", "wav", "ogg", "flac", "m4a",
            "mp4", "mkv", "webm", "mov", "avi", "ttf", "otf", "woff", "woff2", "eot", "zip", "gz", "xz", "tar", "7z", "rar", "jar", "aar",
            "apk", "aab", "dex", "class", "so", "a", "o", "dll", "exe", "bin", "dat", "db", "pdf", "gguf", "onnx", "pyc", "keystore", "jks",
        )

        private val IGNORED_DIRS = setOf(
            ".git", ".svn", ".hg", "node_modules", ".gradle",
            "build", "target", "dist", ".idea", ".vscode",
            "__pycache__", ".next", ".nuxt", "vendor",
            ".DS_Store", "Thumbs.db",
        )

        private val IGNORED_FILES = setOf(
            ".DS_Store", "Thumbs.db", ".gitkeep",
            "package-lock.json", "yarn.lock", "pnpm-lock.yaml",
        )

        private val LANGUAGE_MAP = mapOf(
            "kt" to "Kotlin", "kts" to "Kotlin Script",
            "java" to "Java", "xml" to "XML",
            "json" to "JSON", "gradle" to "Gradle",
            "properties" to "Properties",
            "py" to "Python", "js" to "JavaScript",
            "ts" to "TypeScript", "tsx" to "TSX",
            "jsx" to "JSX", "css" to "CSS",
            "scss" to "SCSS", "html" to "HTML",
            "cpp" to "C++", "c" to "C", "h" to "C Header",
            "hpp" to "C++ Header", "cc" to "C++",
            "cxx" to "C++", "go" to "Go",
            "rs" to "Rust", "swift" to "Swift",
            "yaml" to "YAML", "yml" to "YAML",
            "toml" to "TOML", "ini" to "INI",
            "md" to "Markdown", "txt" to "Text",
            "sh" to "Shell", "bash" to "Bash",
            "zsh" to "Zsh", "env" to "Env",
            "sql" to "SQL", "graphql" to "GraphQL",
            "proto" to "Protobuf", "dockerfile" to "Dockerfile",
            "cmake" to "CMake", "gitignore" to "Gitignore",
            "php" to "PHP", "rb" to "Ruby", "cs" to "C#", "dart" to "Dart",
            "vue" to "Vue", "svelte" to "Svelte", "lua" to "Lua",
            "mjs" to "JavaScript", "cjs" to "JavaScript", "mts" to "TypeScript",
            "scala" to "Scala", "r" to "R", "m" to "Objective-C", "mm" to "Objective-C++",
            "ex" to "Elixir", "exs" to "Elixir", "erl" to "Erlang", "hs" to "Haskell",
            "clj" to "Clojure", "groovy" to "Groovy", "pl" to "Perl", "zig" to "Zig",
            "less" to "Less", "htm" to "HTML", "ps1" to "PowerShell", "bat" to "Batch",
        )

        private const val MAX_DEPTH = 20
        private const val MAX_ENTRIES = 20_000

        fun languageName(ext: String): String = LANGUAGE_MAP[ext] ?: ext.uppercase()

        fun isAsset(path: String): Boolean = path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in ASSET_EXTENSIONS

        fun entries(start: File): Sequence<File> =
            start.walkTopDown()
                .maxDepth(MAX_DEPTH)
                .onEnter { it == start || (it.name !in IGNORED_DIRS && !Files.isSymbolicLink(it.toPath())) }
                .filter { it != start || it.isFile }

        fun walk(start: File): Sequence<File> = entries(start).filter { it.isFile && it.name !in IGNORED_FILES }
    }

    private class Collector {
        val files = ArrayList<FileEntry>()
        val languages = HashMap<String, Int>()
        val full: Boolean get() = files.size >= MAX_ENTRIES

        fun directory(name: String, path: String, uri: Uri? = null) {
            files += FileEntry(name = name, path = path, isDirectory = true, docUri = uri)
        }

        fun file(name: String, path: String, size: Long, uri: Uri? = null) {
            val ext = name.substringAfterLast('.', "").lowercase()
            if (name in IGNORED_FILES) return
            files += FileEntry(
                name = name, path = path, isDirectory = false, sizeBytes = size, extension = ext,
                docUri = uri,
            )
            if (ext in LANGUAGE_MAP) languages.merge(ext, 1, Int::plus)
        }

        fun project(rootPath: String, rootUri: Uri? = null) = WorkspaceProject(
            rootPath = rootPath,
            rootUri = rootUri,
            files = files.sortedBy { it.path.lowercase() },
            totalSizeBytes = files.sumOf { it.sizeBytes },
            fileCount = files.count { !it.isDirectory },
            languageBreakdown = languages,
        )
    }

    suspend fun indexDirectory(rootDir: File): WorkspaceProject = withContext(Dispatchers.IO) {
        if (!rootDir.isDirectory) throw IOException("${rootDir.path} is not a folder")
        if (rootDir.list() == null) throw IOException("${rootDir.path} cannot be read; storage access may be missing")
        val collector = Collector()
        for (entry in entries(rootDir)) {
            ensureActive()
            if (collector.full) break
            if (entry.isDirectory) {
                if (entry.name !in IGNORED_DIRS) collector.directory(entry.name, entry.absolutePath)
            } else {
                collector.file(entry.name, entry.absolutePath, entry.length())
            }
        }
        collector.project(rootDir.absolutePath)
    }

    suspend fun indexDocumentTree(uri: Uri): WorkspaceProject = withContext(Dispatchers.IO) {
        val resolver = context?.contentResolver ?: throw IOException("No context")
        val rootId = DocumentsContract.getTreeDocumentId(uri)
        val rootName = rootId.substringAfterLast(':').substringAfterLast('/').ifBlank { rootId }
        val collector = Collector()
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        fun list(parentId: String, parentPath: String, depth: Int) {
            ensureActive()
            val folders = ArrayList<Pair<String, String>>()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parentId)
            resolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && !collector.full) {
                    val name = cursor.getString(0) ?: continue
                    val id = cursor.getString(2) ?: continue
                    val path = "$parentPath/$name"
                    val document = DocumentsContract.buildDocumentUriUsingTree(uri, id)
                    if (cursor.getString(1) != DocumentsContract.Document.MIME_TYPE_DIR) {
                        collector.file(name, path, if (cursor.isNull(3)) 0L else cursor.getLong(3), document)
                    } else if (name !in IGNORED_DIRS) {
                        collector.directory(name, path, document)
                        folders += id to path
                    }
                }
            }
            if (depth < MAX_DEPTH) folders.forEach { (id, path) -> list(id, path, depth + 1) }
        }

        list(rootId, rootName, 1)
        collector.project(rootName, uri)
    }
}
