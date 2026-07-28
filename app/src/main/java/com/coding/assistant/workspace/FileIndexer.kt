package com.coding.assistant.workspace

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder

data class FileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0,
    val extension: String = "",
    val estimatedTokens: Int = 0,
    val docUri: Uri? = null,
)

data class WorkspaceProject(
    val rootPath: String,
    val rootUri: Uri? = null,
    val files: List<FileEntry> = emptyList(),
    val totalSizeBytes: Long = 0,
    val fileCount: Int = 0,
    val languageBreakdown: Map<String, Int> = emptyMap(),
)

class FileIndexer(private val context: Context) {

    companion object {
        private val SOURCE_EXTENSIONS = setOf(
            "kt", "kts", "java", "xml", "json", "gradle", "properties",
            "py", "js", "ts", "tsx", "jsx", "css", "scss", "html", "htm",
            "cpp", "c", "h", "hpp", "cc", "cxx", "go", "rs", "swift",
            "yaml", "yml", "toml", "ini", "cfg", "conf",
            "md", "txt", "sh", "bash", "zsh", "env", "gitignore",
            "sql", "graphql", "proto", "dockerfile", "cmake",
            "kt", "kts", "gradle", "gradle",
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
        )

        private const val MAX_DEPTH = 20
        private const val CHARS_PER_TOKEN_ESTIMATE = 4
    }

    data class IndexResult(
        val project: WorkspaceProject,
        val structuralMap: String,
    )

    suspend fun indexDirectory(rootDir: File): IndexResult = withContext(Dispatchers.IO) {
        val files = mutableListOf<FileEntry>()
        var totalSize = 0L
        val languageCounts = mutableMapOf<String, Int>()

        fun walk(dir: File, depth: Int = 0) {
            if (depth > MAX_DEPTH) return
            val entries = dir.listFiles() ?: return
            for (entry in entries.sortedBy { it.name.lowercase() }) {
                if (entry.name in IGNORED_FILES) continue
                if (entry.isDirectory && entry.name in IGNORED_DIRS) continue

                val ext = entry.extension.lowercase()

                if (entry.isFile && ext.isNotEmpty() && ext !in SOURCE_EXTENSIONS) continue

                if (entry.isDirectory) {
                    files.add(
                        FileEntry(
                            name = entry.name,
                            path = entry.absolutePath,
                            isDirectory = true,
                        )
                    )
                    walk(entry, depth + 1)
                } else {
                    val size = entry.length()
                    totalSize += size
                    val estimatedTokens = (size / CHARS_PER_TOKEN_ESTIMATE).toInt()
                    files.add(
                        FileEntry(
                            name = entry.name,
                            path = entry.absolutePath,
                            isDirectory = false,
                            sizeBytes = size,
                            extension = ext,
                            estimatedTokens = estimatedTokens,
                        )
                    )
                    languageCounts[ext] = (languageCounts[ext] ?: 0) + 1
                }
            }
        }

        walk(rootDir)

        val project = WorkspaceProject(
            rootPath = rootDir.absolutePath,
            files = files,
            totalSizeBytes = totalSize,
            fileCount = files.count { !it.isDirectory },
            languageBreakdown = languageCounts,
        )

        val structuralMap = buildStructuralMap(project)
        IndexResult(project, structuralMap)
    }

    private fun relativePathFromDocUri(fileDocUri: Uri, treeUri: Uri): String {
        return try {
            val encodedDocId = DocumentsContract.getDocumentId(fileDocUri)
            val encodedTreeId = DocumentsContract.getTreeDocumentId(treeUri)
            val docId = URLDecoder.decode(encodedDocId, "UTF-8")
            val treeId = URLDecoder.decode(encodedTreeId, "UTF-8")
            docId.removePrefix(treeId).trimStart('/')
        } catch (_: Exception) {
            fileDocUri.lastPathSegment?.substringAfterLast(":") ?: fileDocUri.toString()
        }
    }

    suspend fun indexDocumentTree(uri: Uri): IndexResult = withContext(Dispatchers.IO) {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val rootName = docId.substringAfterLast(":")

        val files = mutableListOf<FileEntry>()
        var totalSize = 0L
        val languageCounts = mutableMapOf<String, Int>()

        fun walkTree(parentUri: Uri, depth: Int = 0) {
            if (depth > MAX_DEPTH) return

            val parentDocId = DocumentsContract.getTreeDocumentId(parentUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parentUri, parentDocId)

            context.contentResolver.query(childrenUri, null, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(
                        cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    )
                    val mime = cursor.getString(
                        cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    )
                    val childDocId = cursor.getString(
                        cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    )
                    val size = cursor.getLong(
                        cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                    )
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, childDocId)

                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    val ext = name.substringAfterLast('.', "").lowercase()

                    if (!isDir && ext.isNotEmpty() && ext !in SOURCE_EXTENSIONS) continue
                    if (isDir && name in IGNORED_DIRS) continue
                    if (name in IGNORED_FILES) continue

                    val relativePath = relativePathFromDocUri(docUri, uri)
                    val displayPath = "$rootName/$relativePath"

                    if (isDir) {
                        files.add(
                            FileEntry(name = name, path = displayPath, isDirectory = true, docUri = docUri)
                        )
                        walkTree(docUri, depth + 1)
                    } else {
                        totalSize += size
                        val estimatedTokens = if (size > 0) (size / CHARS_PER_TOKEN_ESTIMATE).toInt() else 0
                        files.add(
                            FileEntry(
                                name = name,
                                path = displayPath,
                                isDirectory = false,
                                sizeBytes = size,
                                extension = ext,
                                estimatedTokens = estimatedTokens,
                                docUri = docUri,
                            )
                        )
                        languageCounts[ext] = (languageCounts[ext] ?: 0) + 1
                    }
                }
            }
        }

        walkTree(uri)

        val project = WorkspaceProject(
            rootPath = rootName,
            rootUri = uri,
            files = files,
            totalSizeBytes = totalSize,
            fileCount = files.count { !it.isDirectory },
            languageBreakdown = languageCounts,
        )

        val structuralMap = buildStructuralMap(project)
        IndexResult(project, structuralMap)
    }

    fun getLanguageName(ext: String): String {
        return LANGUAGE_MAP[ext] ?: ext.uppercase()
    }

    // ==================================================================
    // STRUCTURAL MAP (box-drawing tree)
    // ==================================================================

    fun buildStructuralMap(project: WorkspaceProject): String {
        val sb = StringBuilder()
        sb.appendLine("Project: ${project.rootPath}")
        sb.appendLine("Files: ${project.fileCount}, Size: ${formatSize(project.totalSizeBytes)}")
        sb.appendLine()

        // Build tree from file paths
        val tree = buildPathTree(project)

        // Print tree
        printTree(sb, tree, "")

        // Language breakdown
        if (project.languageBreakdown.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Languages:")
            for ((ext, count) in project.languageBreakdown.entries.sortedByDescending { it.value }) {
                val langName = getLanguageName(ext)
                sb.appendLine("  $langName (.$ext): $count files")
            }
        }

        // Token estimate summary
        val totalEstimatedTokens = project.files.sumOf { it.estimatedTokens }
        sb.appendLine()
        sb.appendLine("Estimated tokens: ${formatNumber(totalEstimatedTokens)}")

        return sb.toString()
    }

    private data class TreeNode(
        val name: String,
        val children: MutableList<TreeNode> = mutableListOf(),
        var isFile: Boolean = false,
        var estimatedTokens: Int = 0,
    )

    private fun buildPathTree(project: WorkspaceProject): TreeNode {
        val root = TreeNode(name = project.rootPath.substringAfterLast("/"))

        for (entry in project.files) {
            val relativePath = when {
                project.rootUri != null -> entry.path.removePrefix(project.rootPath).trimStart('/')
                entry.path.startsWith(project.rootPath) -> entry.path.removePrefix(project.rootPath)
                else -> entry.path
            }
            val parts = relativePath.trimStart('/').split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty()) continue

            var current = root
            for ((i, part) in parts.withIndex()) {
                val isLast = i == parts.lastIndex
                val existing = current.children.find { it.name == part }
                if (existing != null) {
                    current = existing
                    if (isLast) {
                        current.isFile = !entry.isDirectory
                        current.estimatedTokens = entry.estimatedTokens
                    }
                } else {
                    val node = TreeNode(name = part)
                    if (isLast) {
                        node.isFile = !entry.isDirectory
                        node.estimatedTokens = entry.estimatedTokens
                    }
                    current.children.add(node)
                    current = node
                }
            }
        }

        // Sort: directories first, then files, alphabetical
        fun sortTree(node: TreeNode) {
            node.children.sortWith(compareBy<TreeNode> { it.isFile }.thenBy { it.name.lowercase() })
            for (child in node.children) {
                sortTree(child)
            }
        }
        sortTree(root)

        return root
    }

    private fun printTree(sb: StringBuilder, node: TreeNode, indent: String, isLast: Boolean = true) {
        val children = node.children
        for ((i, child) in children.withIndex()) {
            val childIsLast = i == children.lastIndex
            val connector = if (childIsLast) "└── " else "├── "
            val suffix = if (child.isFile) {
                if (child.estimatedTokens > 0) "  (${formatNumber(child.estimatedTokens)} tokens)" else ""
            } else {
                "/"
            }
            sb.appendLine("$indent$connector${child.name}$suffix")
            val childIndent = if (childIsLast) "$indent    " else "$indent│   "
            printTree(sb, child, childIndent, childIsLast)
        }
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> "%.1f MB".format(bytes.toDouble() / (1024 * 1024))
        }
    }

    private fun formatNumber(n: Int): String {
        return when {
            n >= 1_000_000 -> "%.1fM".format(n.toDouble() / 1_000_000)
            n >= 1_000 -> "%.1fK".format(n.toDouble() / 1_000)
            else -> n.toString()
        }
    }
}
