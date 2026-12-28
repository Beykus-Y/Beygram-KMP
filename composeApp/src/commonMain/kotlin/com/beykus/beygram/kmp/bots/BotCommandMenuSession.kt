package com.beykus.beygram.kmp.bots

import io.xbot.tdlib.api.BotCommand
import kotlinx.coroutines.flow.StateFlow

internal data class AdvertisedBotCommand(val command: String, val description: String)

internal data class BotCommandMetadata(
    val commands: List<AdvertisedBotCommand>,
    val ephemeralNames: Set<String>,
    val bounded: Boolean = true,
)

internal class BotCommandMenuSession(
    val botUserId: Long,
    val commands: List<AdvertisedBotCommand>,
    val retired: StateFlow<Boolean>,
    val refreshRequested: StateFlow<Boolean>,
    internal val refreshToken: Any,
    private val current: () -> Boolean,
    val close: () -> Unit,
) {
    fun isCurrent(): Boolean = !retired.value && !refreshRequested.value && current()
}

private val commandSyntax = Regex("[A-Za-z0-9_]{1,32}")

/** Bounded, plain metadata only. A malformed or ephemeral duplicate may not
 * turn the same command token into an ordinary SendMessage suggestion. */
internal fun supportedBotCommands(commands: List<BotCommand>): BotCommandMetadata {
    // An oversized list could hide a denial, so it cannot be used to
    // corroborate or revive a positive command from another exact source.
    if (commands.size > 100) return BotCommandMetadata(emptyList(), emptySet(), bounded = false)
    fun name(command: BotCommand): String = command.command.trim().removePrefix("/").trim()
    val ephemeralNames = commands.filter { it.isEphemeral }
        .map { name(it) }.filter(commandSyntax::matches).map { it.lowercase() }.toSet()
    val ordinary = commands.mapNotNull { item ->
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
    return BotCommandMetadata(ordinary, ephemeralNames)
}

/** The changed native update can supersede an older ordinary list in the
 * RPC, but cannot supersede explicit ephemeral evidence. A contradictory
 * exact source denies that name, not unrelated ordinary commands. */
internal fun mergeBotCommandMetadata(observed: BotCommandMetadata?, returned: BotCommandMetadata): List<AdvertisedBotCommand> {
    if (!returned.bounded || observed?.bounded == false) return emptyList()
    val denied = returned.ephemeralNames + observed?.ephemeralNames.orEmpty()
    return (observed?.commands ?: returned.commands).filterNot { it.command.lowercase() in denied }
}
