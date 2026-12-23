package com.coding.assistant.agent

enum class Effort(
    val skills: Int,
    val searches: Int,
    val followUps: Int,
    val webCalls: Int,
    val reviews: Int,
    val checkEvery: Int,
    val mustRun: Boolean,
    val mustResearch: Boolean,
) {
    LOW(skills = 1, searches = 1, followUps = 0, webCalls = 1, reviews = 0, checkEvery = 0, mustRun = false, mustResearch = false),
    MEDIUM(skills = 1, searches = 1, followUps = 0, webCalls = 4, reviews = 1, checkEvery = 0, mustRun = false, mustResearch = false),
    HIGH(skills = 2, searches = 2, followUps = 1, webCalls = 7, reviews = 2, checkEvery = 0, mustRun = true, mustResearch = true),
    VERY_HIGH(skills = 2, searches = 3, followUps = 3, webCalls = 12, reviews = 3, checkEvery = 3, mustRun = true, mustResearch = true);

    companion object {
        fun named(name: String?): Effort = entries.firstOrNull { it.name == name } ?: MEDIUM
    }
}
