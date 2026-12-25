package com.coding.assistant.agent

import com.coding.assistant.skills.Skill
import com.coding.assistant.skills.SkillSet

class SkillChooser(
    private val aside: Aside,
    private val more: () -> List<SkillSet> = { emptyList() },
    private val get: suspend (SkillSet) -> Boolean = { false },
    private val skills: () -> List<Skill>,
) {
    private val loaded = LinkedHashSet<String>()

    fun reset() = loaded.clear()

    fun reminder(): String {
        val gone = skills().filter { it.id in loaded && !aside.inChat(headerOf(it)) }
        return if (gone.isEmpty()) "" else "[Skills chosen for this task: ${gone.joinToString { it.id }}. Call use_skill to read one again]"
    }

    suspend fun choose(count: Int): String? {
        val offered = skills().filterNot { aside.inChat(headerOf(it)) }
        val sets = more()
        val all = offered.map { it.id to it.description } + sets.map { it.id to it.description }
        if (all.isEmpty()) return null
        val list = all.withIndex().joinToString("\n") { (i, it) -> "${i + 1}. ${it.first}: ${it.second.take(MAX_ABOUT)}" }
        val reply = aside.ask(
            "$ASK\n$list\n\nReply only with the ${if (count == 1) "one id that fits best" else "ids that fit, at most $count, best first"}, or NONE.",
            START, REPLY_TOKENS,
        )
        val picked = pick(reply, all.map { it.first }, count).flatMap { id ->
            val set = sets.firstOrNull { it.id == id } ?: return@flatMap listOf(id)
            if (get(set)) skills().filter { it.set == set.name }.map { it.id } else emptyList()
        }
        return picked.mapNotNull(::load).joinToString("\n\n").ifEmpty { null }
    }

    fun require(ids: List<String>): String? {
        var spent = 0
        return ids.filterNot { id -> skills().any { it.id == id && aside.inChat(headerOf(it)) } }
            .mapNotNull { id -> load(id, spent)?.also { spent += it.length } }.joinToString("\n\n").ifEmpty { null }
    }

    fun load(id: String): String? = load(id, 0)

    private fun load(id: String, spent: Int): String? {
        val skill = skills().let { all -> all.firstOrNull { it.id.equals(id.trim(), true) } ?: all.firstOrNull { it.name.equals(id.trim(), true) } } ?: return null
        loaded += skill.id
        val room = (aside.roomInChars(RESERVE) - spent).let { if (spent == 0) it else it / 2 }.also { if (spent > 0 && it < MIN_BODY) return null }.coerceIn(MIN_BODY, Skill.MAX_BODY)
        val cut = if (skill.body.length > room) "\n(the rest did not fit)" else ""
        return "${headerOf(skill)}\n${skill.body.take(room)}$cut"
    }

    private fun headerOf(skill: Skill) = "[SKILL ${skill.id}: how to do this kind of work well. The user's own request comes first.]"

    companion object {
        private const val START = "Skills: "
        private const val REPLY_TOKENS = 40
        private const val RESERVE = 1_500
        private const val MIN_BODY = 1_200
        private const val MAX_ABOUT = 140
        private const val ASK =
            "Before you go on, choose the skill guides that would clearly help with the user's last request. Do not call a tool and do not " +
                "answer the request now. The guides:"

        private val number = Regex("""\b\d{1,2}\b""")

        fun pick(reply: String, ids: List<String>, count: Int): List<String> {
            val words = reply.lowercase()
            val named = ids.mapNotNull { id ->
                Regex("""(?<![\w-])${Regex.escape(id.lowercase())}(?![\w-])""").find(words)?.let { it.range.first to id }
            }.sortedBy { it.first }.map { it.second }
            return named.ifEmpty { number.findAll(words).mapNotNull { ids.getOrNull(it.value.toInt() - 1) }.distinct().toList() }.take(count)
        }
    }
}
