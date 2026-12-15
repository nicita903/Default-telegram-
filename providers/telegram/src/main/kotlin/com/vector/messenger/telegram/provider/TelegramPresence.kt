package com.vector.messenger.telegram.provider

/** Online option state is local to one TDLib session. Remote visibility is independent. */
class TelegramPresence {
    private var observed: Triple<Long, Long, Boolean>? = null

    fun desired(owner: Long, epoch: Long, foreground: Boolean, allowed: Boolean): Boolean? {
        if (owner <= 0) return null
        val online = foreground && allowed
        return online.takeIf { observed != Triple(owner, epoch, it) }
    }

    fun observed(owner: Long, epoch: Long, online: Boolean) {
        observed = Triple(owner, epoch, online)
    }

    // A timed-out write may still have changed TDLib's option.
    fun invalidate() { observed = null }
}

/** TDLib treats an absent value and optionValueEmpty as enabling its online option. */
fun telegramEnablesOnline(valueType: String?, value: Boolean): Boolean =
    when (valueType) {
        null, "optionValueEmpty" -> true
        "optionValueBoolean" -> value
        else -> false
    }
