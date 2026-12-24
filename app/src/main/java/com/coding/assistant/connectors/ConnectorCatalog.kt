package com.coding.assistant.connectors

object ConnectorCatalog {
    const val GITHUB = "github"

    const val GOOGLE = "google"
    const val GOOGLE_SETUP =
        "https://console.cloud.google.com/auth/overview/personal?apis=ws,wsmcp,tasksmcp&clientType=desktop&isAgent=true"

    private fun google(id: String, name: String, host: String, summary: String, vararg scopes: String) = Connector(
        id, name, "https://$host.googleapis.com/mcp/v1", summary, auth = Auth.GOOGLE,
        scope = scopes.joinToString(" ") { "https://www.googleapis.com/auth/$it" },
    )

    val presets: List<Connector> = listOf(
        google("gmail", "Gmail", "gmailmcp", "search, read, label, draft and send email", "gmail.modify"),
        google(
            "google-calendar", "Google Calendar", "calendarmcp", "calendars, events and free time",
            "calendar.calendarlist.readonly", "calendar.events", "calendar.events.freebusy",
        ),
        google("google-drive", "Google Drive", "drivemcp", "find, read and create files", "drive.readonly", "drive.file"),
        google("google-docs", "Google Docs", "docsmcp", "read and edit documents", "documents", "drive.readonly"),
        google("google-sheets", "Google Sheets", "sheetsmcp", "read and edit spreadsheets", "spreadsheets", "drive.readonly"),
        google("google-tasks", "Google Tasks", "tasksmcp", "to-do lists", "tasks"),
        Connector(
            "notion", "Notion", "https://mcp.notion.com/mcp",
            "pages and databases in Notion", auth = Auth.SIGN_IN,
        ),
        Connector(
            "todoist", "Todoist", "https://ai.todoist.net/mcp",
            "tasks and projects in Todoist", auth = Auth.SIGN_IN,
        ),
        Connector(
            "atlassian", "Atlassian", "https://mcp.atlassian.com/v1/mcp",
            "Jira issues and Confluence pages", auth = Auth.SIGN_IN,
        ),
        Connector(
            "zapier", "Zapier", "https://mcp.zapier.com/api/v1/connect",
            "actions in thousands of apps, such as Outlook and Slack", auth = Auth.SIGN_IN,
        ),
        Connector(
            "context7", "Context7", "https://mcp.context7.com/mcp",
            "current documentation and examples for libraries",
        ),
        Connector(
            "deepwiki", "DeepWiki", "https://mcp.deepwiki.com/mcp",
            "questions about how a public GitHub repository works",
        ),
        Connector(
            "grep", "Grep", "https://mcp.grep.app",
            "real code examples searched across public GitHub repositories",
        ),
        Connector(
            "microsoft-learn", "Microsoft Learn", "https://learn.microsoft.com/api/mcp",
            "Microsoft, Azure and .NET documentation",
        ),
        Connector(
            "huggingface", "Hugging Face", "https://huggingface.co/mcp",
            "models, datasets and repositories on Hugging Face", auth = Auth.OPTIONAL,
        ),
        Connector(
            "cloudflare-docs", "Cloudflare Docs", "https://docs.mcp.cloudflare.com/mcp",
            "Cloudflare documentation",
        ),
        Connector(
            "aws-knowledge", "AWS Knowledge", "https://knowledge-mcp.global.api.aws",
            "AWS documentation and regional availability",
        ),
        Connector(
            "exa", "Exa", "https://mcp.exa.ai/mcp",
            "web search and page reading",
        ),
        Connector(
            "tavily", "Tavily", "https://mcp.tavily.com/mcp/",
            "web search and page extraction", auth = Auth.TOKEN,
        ),
        Connector(
            GITHUB, "GitHub MCP", "https://api.githubcopilot.com/mcp/",
            "repositories, issues, pull requests and actions", auth = Auth.TOKEN,
        ),
        Connector(
            "linear", "Linear", "https://mcp.linear.app/mcp",
            "issues and projects in Linear", auth = Auth.SIGN_IN,
        ),
        Connector(
            "supabase", "Supabase", "https://mcp.supabase.com/mcp",
            "Supabase projects and databases", auth = Auth.SIGN_IN,
        ),
        Connector(
            "neon", "Neon", "https://mcp.neon.tech/mcp",
            "Neon Postgres projects and databases", auth = Auth.SIGN_IN,
        ),
    )
}
