package com.example.engine

import java.util.Locale

sealed class LocalCommandResult {
    data object EmergencyStop : LocalCommandResult()
    data object ConfirmYes : LocalCommandResult()
    data object ConfirmNo : LocalCommandResult()
    data object GoBack : LocalCommandResult()
    data object GoHome : LocalCommandResult()
    data object RecentApps : LocalCommandResult()
    data object OpenNotifications : LocalCommandResult()
    data object ScrollDown : LocalCommandResult()
    data object ScrollUp : LocalCommandResult()
    data object VolumeUp : LocalCommandResult()
    data object VolumeDown : LocalCommandResult()
    data object LockScreen : LocalCommandResult()
    data object ShowNumbers : LocalCommandResult()
    data object HideNumbers : LocalCommandResult()
    data class TapNumber(val number: Int) : LocalCommandResult()
    data object StopListening : LocalCommandResult()
    data object EnterSleepMode : LocalCommandResult()
    data object WakeUp : LocalCommandResult()
}

/**
 * Tier 1 — Offline Local Rules Engine (0ms, $0).
 * Handles emergency kill-switch, spoken confirmations, Sleep/Wake Up mode transitions,
 * system navigation, scrolling, volume, lock screen, and Numbers Mode completely offline.
 */
object LocalCommandParser {

    private val NUMBER_WORDS = mapOf(
        "zero" to 0, "one" to 1, "won" to 1, "two" to 2, "to" to 2, "too" to 2,
        "three" to 3, "four" to 4, "for" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "ate" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
        "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20,
        "thirty" to 30, "forty" to 40, "fifty" to 50
    )

    private val TAP_NUMBER_REGEX = Regex("^(?:tap|click|press|select|open number|number)\\s+(.+)$")

    fun normalize(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Checks instant emergency kill-switch phrases ("Stop" or "Cancel") even on partial speech.
     */
    fun isEmergencyKillSwitch(raw: String): Boolean {
        val norm = normalize(raw)
        if (norm.isEmpty()) return false
        return norm == "stop" ||
            norm == "cancel" ||
            norm == "abort" ||
            norm == "stop everything" ||
            norm == "cancel that" ||
            norm.endsWith(" stop") ||
            norm.endsWith(" cancel")
    }

    fun isWakeUpPhrase(raw: String): Boolean {
        val norm = normalize(raw)
        return norm in setOf("wake up", "resume listening", "start listening")
    }

    /**
     * Strips configurable wake phrase (default "Hey Assistant") when wake-phrase-only mode is active
     * (e.g., during video/media playback or Sleep mode). Returns null if the wake phrase wasn't spoken
     * so background video audio never triggers accidental commands.
     */
    fun extractCommandAfterWakePhrase(
        raw: String,
        wakePhraseRequired: Boolean,
        wakePhrase: String,
        awaitingConfirmation: Boolean
    ): String? {
        val norm = normalize(raw)
        if (norm.isEmpty()) return null
        if (awaitingConfirmation) return norm
        if (isWakeUpPhrase(norm)) return norm

        val wakeNorm = normalize(wakePhrase)
        if (wakeNorm.isNotEmpty() && norm.startsWith(wakeNorm)) {
            val remainder = norm.removePrefix(wakeNorm).trim()
            return remainder.ifEmpty { "wake up" }
        }
        if (wakeNorm.isNotEmpty() && norm.contains(" $wakeNorm ")) {
            val after = norm.substringAfter(" $wakeNorm ").trim()
            if (after.isNotEmpty()) return after
        }

        if (wakePhraseRequired) {
            return null
        }

        if (isEmergencyKillSwitch(norm)) return norm
        return raw.trim()
    }

    fun parseConfirmationResponse(raw: String): LocalCommandResult? {
        val norm = normalize(raw)
        return when {
            norm in setOf("yes", "yeah", "yep", "confirm", "proceed", "do it", "send it", "okay", "ok", "yes please") ->
                LocalCommandResult.ConfirmYes
            norm in setOf("no", "nope", "cancel", "stop", "abort", "dont", "don t", "never mind", "nevermind") ->
                LocalCommandResult.ConfirmNo
            else -> null
        }
    }

    fun parseLocalCommand(raw: String): LocalCommandResult? {
        val norm = normalize(raw)
        if (norm.isEmpty()) return null

        if (isWakeUpPhrase(norm)) {
            return LocalCommandResult.WakeUp
        }

        if (norm in setOf("sleep", "pause listening", "go to sleep", "sleep mode", "quiet mode")) {
            return LocalCommandResult.EnterSleepMode
        }

        if (norm == "stop listening") {
            return LocalCommandResult.StopListening
        }

        if (isEmergencyKillSwitch(norm)) {
            return LocalCommandResult.EmergencyStop
        }

        return when (norm) {
            "go back", "back", "navigate back" -> LocalCommandResult.GoBack
            "home", "go home", "home screen" -> LocalCommandResult.GoHome
            "recent apps", "recents", "show recent apps", "overview", "app switcher" -> LocalCommandResult.RecentApps
            "notifications", "open notifications", "show notifications", "notification shade" -> LocalCommandResult.OpenNotifications
            "scroll down", "swipe down", "page down" -> LocalCommandResult.ScrollDown
            "scroll up", "swipe up", "page up" -> LocalCommandResult.ScrollUp
            "volume up", "turn volume up", "turn up volume", "louder", "increase volume" -> LocalCommandResult.VolumeUp
            "volume down", "turn volume down", "turn down volume", "quieter", "decrease volume", "lower volume" -> LocalCommandResult.VolumeDown
            "lock screen", "lock phone", "lock device" -> LocalCommandResult.LockScreen
            "show numbers", "numbers on", "turn on numbers", "display numbers" -> LocalCommandResult.ShowNumbers
            "hide numbers", "numbers off", "turn off numbers", "clear numbers", "remove numbers" -> LocalCommandResult.HideNumbers
            else -> parseTapNumber(norm)
        }
    }

    private fun parseTapNumber(norm: String): LocalCommandResult.TapNumber? {
        val match = TAP_NUMBER_REGEX.matchEntire(norm) ?: return null
        val token = match.groupValues[1].trim()
        val number = parseSpokenNumber(token) ?: return null
        return if (number in 1..99) LocalCommandResult.TapNumber(number) else null
    }

    internal fun parseSpokenNumber(token: String): Int? {
        token.toIntOrNull()?.let { return it }
        NUMBER_WORDS[token]?.let { return it }
        val parts = token.split(" ")
        if (parts.size == 2) {
            val tens = NUMBER_WORDS[parts[0]]
            val ones = NUMBER_WORDS[parts[1]]
            if (tens != null && ones != null && tens >= 20 && ones in 1..9) {
                return tens + ones
            }
        }
        return null
    }
}
