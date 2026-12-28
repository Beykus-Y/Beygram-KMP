package com.beykus.beygram.kmp.bots

import io.xbot.tdlib.api.BotCommand
import kotlinx.coroutines.flow.StateFlow

internal data class AdvertisedBotCommand(val command: String, val description: String)

internal class BotCommandMenuSession(
    val botUserId: Long,
    val commands: List<AdvertisedBotCommand>,
    val retired: StateFlow<Boolean>,
    val refreshRequested: StateFlow<Boolean>,
    internal val refreshToken: Any,
    private val current: () -> Boolean,
    val close: () -> Unit,
) {
    fun isCurrent(): Boolean = !retired.value && current()
}

private val commandSyntax = Regex("[A-Za-z0-9_]{1,32}")

/** Bounded, plain metadata only. A malformed or ephemeral duplicate may not
 * turn the same command token into an ordinary SendMessage suggestion. */
internal fun supportedBotCommands(commands: List<BotCommand>): List<AdvertisedBotCommand> {
    if (commands.size > 100) return emptyList()
    fun name(command: BotCommand): String = command.command.trim().removePrefix("/").trim()
    val ephemeralNames = commands.filter { it.isEphemeral }
        .map { name(it).lowercase() }.toSet()
    return commands.mapNotNull { item ->
        val token = name(item)
        if (item.isEphemeral || !commandSyntax.matches(token) || token.lowercase() in ephemeralNames) null
        else {
            // Reject excess or control-character descriptions, not the valid
            // command itself. No linkification or rich/remote rendering.
            val description = item.description.trim().takeIf {
                it.length <= 256 && it.none { ch -> (ch.code < 32 || ch.code in 127..159) && ch != '\n' && ch != '\t' }
            }.orEmpty()
            AdvertisedBotCommand(token, description)
        }
    }.distinctBy { it.command.lowercase() }
}
