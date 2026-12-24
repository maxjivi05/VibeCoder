package com.coding.assistant.workspace

import org.eclipse.jgit.transport.CredentialItem
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider

class GitHubCredentials(token: String) : UsernamePasswordCredentialsProvider("x-access-token", token) {
    override fun get(uri: URIish?, vararg items: CredentialItem?): Boolean =
        uri != null && uri.port in HTTPS_PORTS && GitHubAuth.isGitHub("${uri.scheme}://${uri.host}/") && super.get(uri, *items)

    private companion object {
        val HTTPS_PORTS = setOf(-1, 443)
    }
}
