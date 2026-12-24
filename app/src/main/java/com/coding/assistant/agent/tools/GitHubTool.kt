package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.int
import com.coding.assistant.agent.text
import com.coding.assistant.agent.word
import com.coding.assistant.net.Web
import com.coding.assistant.workspace.GitInfo
import com.coding.assistant.workspace.GitHubAuth
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException

class GitHubTool(
    private val web: Web,
    private val workspace: ToolWorkspace,
    private val token: () -> String?,
) : AgentTool {
    override val name = "github"
    override val description =
        "GitHub API. action: search_repos, search_code, my_repos, repo, list_files, read_file, issues, issue, " +
            "pulls, pull, pull_diff, create_issue, comment, create_pull. repo defaults to the open project."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "action" to ToolProperty("string", "What to do"),
            "repo" to ToolProperty("string", "owner/name"),
            "query" to ToolProperty("string", "Search text"),
            "path" to ToolProperty("string", "File or folder path"),
            "ref" to ToolProperty("string", "Branch, tag or commit"),
            "number" to ToolProperty("integer", "Issue or pull request number"),
            "page" to ToolProperty("integer", "Page of a long list, starting at 1"),
            "title" to ToolProperty("string", "Title to create"),
            "body" to ToolProperty("string", "Text to post"),
            "head" to ToolProperty("string", "Branch with the changes"),
            "base" to ToolProperty("string", "Branch to merge into"),
        ),
        required = listOf("action"),
    )

    private val writes = setOf("create_issue", "comment", "create_pull")

    override suspend fun review(args: ToolArgs): ApprovalRequest? {
        val action = args.word("action")?.lowercase()?.takeIf { it in writes } ?: return null
        val repo = repoOf(args) ?: return null
        val target = args.int("number")?.let { "#$it" }.orEmpty()
        val branches = args.word("head")?.let { "\n$it → ${args.word("base") ?: "default branch"}" }.orEmpty()
        val title = args.word("title")?.let { "\n$it" }.orEmpty()
        return ApprovalRequest(
            ApprovalRequest.Kind.GITHUB, "$action $repo$target$branches$title\n${args.text("body").orEmpty()}".trimEnd(),
        )
    }

    private fun repoOf(args: ToolArgs): String? {
        val source = args.word("repo") ?: workspace.project?.let { GitInfo.remoteOf(it.path) }
        val remote = source?.let(GitHubAuth::normalizeRepoUrl)
        return remote?.takeIf(GitHubAuth::isGitHub)?.let(GitInfo::slugOf)?.takeIf { it.isNotBlank() }
    }

    override suspend fun execute(args: ToolArgs): ToolResult = try {
        ToolResult.Success(run(args))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ToolResult.Error(e.message ?: e.javaClass.simpleName)
    }

    private suspend fun run(args: ToolArgs): String {
        fun need(key: String) = args.word(key) ?: throw IOException("Missing required arg: $key")
        fun number() = args.int("number") ?: throw IOException("Missing required arg: number")
        val action = need("action").lowercase()
        val page = (args.int("page") ?: 1).coerceAtLeast(1)
        val paged = mapOf("page" to page.toString())
        fun rows(reply: JsonElement, size: Int = PAGE, keep: (JsonObject) -> Boolean = { true }, line: (JsonObject) -> String): String {
            val items = itemsOf(reply)
            val more = if (items.size >= size) "\n... there may be more; pass page ${page + 1}" else ""
            return list(items.filter(keep), size, line) + more
        }
        when (action) {
            "search_repos" -> return rows(get(url("search", "repositories", query = paged + ("q" to need("query")))), line = ::repoLine)
            "search_code" -> {
                val scope = args.word("repo")?.let { repoOf(args) }?.let { " repo:$it" }.orEmpty()
                return rows(get(url("search", "code", query = paged + ("q" to need("query") + scope)))) {
                    "${it.child("repository").str("full_name")}/${it.str("path")}"
                }
            }
            "my_repos" -> {
                if (token().isNullOrBlank()) throw IOException("No GitHub token is configured")
                return rows(get(url("user", "repos", query = paged + ("sort" to "pushed"))), line = ::repoLine)
            }
        }
        val repo = repoOf(args) ?: throw IOException(
            args.word("repo")?.let { "\"$it\" is not a repository. Pass repo as owner/name" }
                ?: "Pass repo as owner/name; the open project has no GitHub remote",
        )
        val (owner, repoName) = repo.split('/', limit = 2)
        fun repoUrl(vararg parts: String, query: Map<String, String> = emptyMap()) =
            url("repos", owner, repoName, *parts, query = query)
        val ref = args.word("ref")?.let { mapOf("ref" to it) }.orEmpty()
        val path = args.word("path").orEmpty().split('/').filter { it.isNotEmpty() && it != "." }.toTypedArray()
        return when (action) {
            "repo" -> describeRepo(get(repoUrl()) as JsonObject)
            "list_files" -> list(itemsOf(get(repoUrl("contents", *path, query = ref))), MAX_FILES) {
                it.str("path") + if (it.str("type") == "dir") "/" else ""
            }
            "read_file" -> {
                if (path.isEmpty()) need("path")
                text(repoUrl("contents", *path, query = ref), "application/vnd.github.raw+json")
            }
            "issues" -> rows(
                get(repoUrl("issues", query = paged + mapOf("state" to "open", "per_page" to ISSUES.toString()))),
                ISSUES, keep = { "pull_request" !in it }, line = ::issueLine,
            )
            "pulls" -> rows(get(repoUrl("pulls", query = paged + ("state" to "open"))), line = ::issueLine)
            "issue", "pull" -> {
                val item = get(repoUrl(if (action == "pull") "pulls" else "issues", number().toString())) as JsonObject
                val pages = ((item.str("comments").toIntOrNull() ?: 0) + PAGE - 1) / PAGE
                val recent = (maxOf(1, pages - 1)..maxOf(1, pages)).flatMap { page ->
                    get(repoUrl("issues", number().toString(), "comments", query = mapOf("page" to page.toString()))) as JsonArray
                }
                thread(item, JsonArray(recent))
            }
            "pull_diff" -> text(repoUrl("pulls", number().toString()), "application/vnd.github.diff")
            "create_issue" -> created(post(repoUrl("issues"), buildJsonObject {
                put("title", need("title"))
                put("body", args.text("body").orEmpty())
            }))
            "comment" -> created(post(repoUrl("issues", number().toString(), "comments"), buildJsonObject {
                put("body", need("body"))
            }))
            "create_pull" -> created(post(repoUrl("pulls"), buildJsonObject {
                put("title", need("title"))
                put("body", args.text("body").orEmpty())
                put("head", need("head"))
                put("base", args.word("base") ?: (get(repoUrl()) as JsonObject).str("default_branch"))
            }))
            else -> throw IOException("Unknown github action: $action")
        }
    }

    private fun url(vararg parts: String, query: Map<String, String> = emptyMap()): HttpUrl =
        "https://api.github.com".toHttpUrl().newBuilder().apply {
            parts.forEach(::addPathSegment)
            query.forEach { (k, v) -> addQueryParameter(k, v) }
            if ("per_page" !in query) addQueryParameter("per_page", PAGE.toString())
        }.build()

    private suspend fun raw(
        url: HttpUrl, accept: String = "application/vnd.github+json", body: String? = null, maxBytes: Int = MAX_JSON_BYTES,
    ): Web.Page {
        val page = web.fetch(
            url.toString(), accept = accept, bearer = token(), jsonBody = body, maxBytes = maxBytes,
        )
        if (page.code in 200..299) return page
        val reason = runCatching { (Web.json.parseToJsonElement(page.body) as JsonObject).str("message") }.getOrDefault("")
        val hint = when (page.code) {
            401 -> " (the GitHub token is not valid)"
            403, 429 -> if (token().isNullOrBlank()) " (add a GitHub token for a higher rate limit)" else ""
            404 -> if (token().isNullOrBlank()) " (private repositories need a GitHub token)" else ""
            else -> ""
        }
        throw IOException("GitHub answered HTTP ${page.code} $reason$hint".trim())
    }

    private suspend fun text(url: HttpUrl, accept: String): String =
        raw(url, accept, maxBytes = MAX_TEXT_BYTES).let { if (it.truncated) "${it.body}\n... (cut here; the rest is too large)" else it.body }

    private suspend fun json(url: HttpUrl, body: String? = null): JsonElement {
        val page = raw(url, body = body)
        if (page.truncated) throw IOException("GitHub's reply is too large; narrow the request")
        return Web.json.parseToJsonElement(page.body)
    }

    private suspend fun get(url: HttpUrl): JsonElement = json(url)

    private suspend fun post(url: HttpUrl, body: JsonObject): JsonObject {
        if (token().isNullOrBlank()) throw IOException("No GitHub token is configured")
        return json(url, body.toString()) as JsonObject
    }

    private fun created(reply: JsonObject): String = "Created ${reply.str("html_url")}"

    private fun itemsOf(reply: JsonElement): List<JsonObject> =
        (reply as? JsonArray ?: (reply as? JsonObject)?.get("items") as? JsonArray ?: throw IOException("That path is a file; use read_file"))
            .filterIsInstance<JsonObject>()

    private fun list(rows: List<JsonObject>, limit: Int, line: (JsonObject) -> String): String {
        val more = if (rows.size > limit) "\n... ${rows.size - limit} more" else ""
        return rows.take(limit).joinToString("\n", transform = line).ifBlank { "Nothing found" } + more
    }

    private fun repoLine(repo: JsonObject): String {
        val about = repo.str("description").take(140)
        return "${repo.str("full_name")} ★${repo.str("stargazers_count")} ${repo.str("language")} $about".trimEnd()
    }

    private fun issueLine(issue: JsonObject): String =
        "#${issue.str("number")} ${issue.str("title")} (${issue.child("user").str("login")}, ${issue.str("updated_at").take(10)})"

    private fun describeRepo(repo: JsonObject): String = buildString {
        appendLine(repoLine(repo))
        appendLine("Default branch: ${repo.str("default_branch")}")
        appendLine("Open issues and pull requests: ${repo.str("open_issues_count")}")
        appendLine("Licence: ${repo.child("license").str("spdx_id").ifBlank { "none" }}")
        append(repo.str("html_url"))
    }

    private fun thread(item: JsonObject, comments: JsonElement): String = buildString {
        appendLine("${issueLine(item)} [${item.str("state")}]")
        val head = item.child("head").str("ref")
        if (head.isNotBlank()) appendLine("$head → ${item.child("base").str("ref")}")
        appendLine(item.str("body").take(MAX_TEXT))
        (comments as? JsonArray).orEmpty().filterIsInstance<JsonObject>().takeLast(MAX_COMMENTS).forEach {
            appendLine("--- ${it.child("user").str("login")}: ${it.str("body").take(MAX_COMMENT_TEXT)}")
        }
    }.trimEnd()

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.child(key: String): JsonObject = this[key] as? JsonObject ?: JsonObject(emptyMap())

    private companion object {
        const val PAGE = 20
        const val MAX_FILES = 200
        const val ISSUES = 50
        const val MAX_TEXT_BYTES = 1024 * 1024
        const val MAX_JSON_BYTES = 4 * 1024 * 1024
        const val MAX_TEXT = 4000
        const val MAX_COMMENTS = 10
        const val MAX_COMMENT_TEXT = 800
    }
}
