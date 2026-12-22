package com.coding.assistant.connectors

object ConnectorCatalog {
    const val GITHUB = "github"

    val presets: List<Connector> = listOf(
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
            "models, datasets and repositories on Hugging Face",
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
            "web search and page extraction", needsToken = true,
        ),
        Connector(
            GITHUB, "GitHub MCP", "https://api.githubcopilot.com/mcp/",
            "repositories, issues, pull requests and actions", needsToken = true,
        ),
        Connector(
            "linear", "Linear", "https://mcp.linear.app/mcp",
            "issues and projects in Linear", needsToken = true,
        ),
        Connector(
            "supabase", "Supabase", "https://mcp.supabase.com/mcp",
            "Supabase projects and databases", needsToken = true,
        ),
        Connector(
            "neon", "Neon", "https://mcp.neon.tech/mcp",
            "Neon Postgres projects and databases", needsToken = true,
        ),
    )
}
