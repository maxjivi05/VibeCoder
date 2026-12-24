package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.flag
import com.coding.assistant.agent.int
import com.coding.assistant.agent.word
import com.coding.assistant.workspace.GitInfo
import com.coding.assistant.workspace.GitService
import kotlinx.coroutines.CancellationException

class GitTool(
    private val git: GitService,
    private val workspace: ToolWorkspace,
) : AgentTool {
    override val name = "git"
    override val available: Boolean get() = workspace.project != null
    override val description =
        "Git in the project folder. action: status, diff, log, branches, checkout, create_branch, commit, pull, push, init."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "action" to ToolProperty("string", "What to do"),
            "message" to ToolProperty("string", "Commit message"),
            "path" to ToolProperty("string", "Limit diff or commit to this path"),
            "branch" to ToolProperty("string", "Branch for checkout or create_branch"),
            "staged" to ToolProperty("boolean", "Diff staged changes"),
            "limit" to ToolProperty("integer", "Number of log entries"),
        ),
        required = listOf("action"),
    )
    override val timeoutSeconds = 300L

    private fun actionOf(args: ToolArgs): String? =
        args.word("action")?.lowercase()?.removePrefix("git ")?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }

    override suspend fun review(args: ToolArgs): ApprovalRequest? {
        if (actionOf(args) != "push") return null
        val dir = workspace.project ?: return null
        val root = git.findRoot(dir)?.path ?: return null
        val target = git.pushUrl(dir)
        return ApprovalRequest(
            ApprovalRequest.Kind.GIT, "git push ${GitInfo.branchOf(root)} → $target",
        )
    }

    override suspend fun execute(args: ToolArgs): ToolResult {
        val dir = workspace.project ?: return ToolResult.Error("No project folder is open")
        fun need(key: String) = args.word(key) ?: throw IllegalArgumentException("Missing required arg: $key")
        return try {
            ToolResult.Success(
                when (val action = actionOf(args) ?: need("action")) {
                    "status" -> git.status(dir)
                    "diff" -> git.diff(dir, args.word("path"), args.flag("staged"))
                    "log" -> git.log(dir, args.int("limit") ?: 10)
                    "branches", "branch" -> git.branches(dir)
                    "checkout", "switch" -> git.checkout(dir, need("branch"), create = false)
                    "create_branch" -> git.checkout(dir, need("branch"), create = true)
                    "commit" -> git.commit(dir, need("message"), listOfNotNull(args.word("path")))
                    "pull" -> git.pull(dir)
                    "push" -> git.push(dir)
                    "init" -> git.init(dir)
                    "add", "stage" -> "Not needed: commit takes every change, or only path when you pass it."
                    else -> throw IllegalArgumentException("Unknown git action: $action")
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.Error(git.redact(e.message ?: e.javaClass.simpleName))
        }
    }
}
