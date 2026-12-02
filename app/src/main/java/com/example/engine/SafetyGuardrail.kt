package com.example.engine

import com.example.data.AgentToolCall
import com.example.data.PrunedScreenSnapshot
import com.example.data.UiNodeSnapshot
import java.util.Locale

sealed class GuardrailVerdict {
    data object Allowed : GuardrailVerdict()
    data class BlockedProtectedScreen(val reason: String) : GuardrailVerdict()
    data class RequiresConfirmation(val prompt: String) : GuardrailVerdict()
}

/**
 * Safety Guardrail that executes normal actions immediately (typing, searching, opening apps,
 * scrolling, clicking videos, playing music, sending normal WhatsApp/SMS messages, regular calls)
 * and ONLY triggers "Say Yes or Cancel" for genuinely high-risk actions:
 * - Financial / Payments (Pay, Send Money, Transfer, Buy Now, Place Order, UPI/banking confirmation)
 * - Destructive Actions (Delete, Delete Account, Clear Data, Uninstall, Format, Factory Reset)
 * - Security Changes (changing passwords, PINs, or disabling device security)
 */
object SafetyGuardrail {

    // Strictly high-risk phrases only — NEVER includes normal "send", "call", "dial", "search", "submit", or "confirm" alone
    private val HIGH_RISK_PHRASES = listOf(
        // Financial / Payments
        "pay", "pay now", "send money", "transfer", "buy now", "place order",
        "complete purchase", "checkout", "confirm payment", "authorize payment",
        "pay via upi", "upi pay", "confirm transfer", "make payment",
        // Destructive Actions
        "delete", "delete account", "clear data", "uninstall", "format",
        "factory reset", "erase all data", "reset device",
        // Security Changes
        "change password", "change pin", "reset pin", "disable security",
        "remove screen lock", "turn off lock", "disable biometric", "remove fingerprint"
    )

    private val HIGH_RISK_INTENT_REGEX = Regex(
        "\\b(send money|transfer money|pay now|buy now|place order|upi|delete account|clear data|uninstall|factory reset|format device|change password|change pin|disable security)\\b",
        RegexOption.IGNORE_CASE
    )

    fun evaluate(
        toolCall: AgentToolCall,
        screenSnapshot: PrunedScreenSnapshot,
        userGoal: String,
        targetNode: UiNodeSnapshot? = null,
        confirmHighRiskOnly: Boolean = true
    ): GuardrailVerdict {
        if (screenSnapshot.isProtectedScreen) {
            return GuardrailVerdict.BlockedProtectedScreen(
                screenSnapshot.protectedReason ?: "Protected PIN or password screen cannot be controlled"
            )
        }

        // Normal non-click tools (including type_text, open_app, scroll, global_action) ALWAYS execute immediately
        if (toolCall is AgentToolCall.TypeText ||
            toolCall is AgentToolCall.Scroll ||
            toolCall is AgentToolCall.OpenApp ||
            toolCall is AgentToolCall.GlobalAction ||
            toolCall is AgentToolCall.TakeScreenshot ||
            toolCall is AgentToolCall.TaskComplete
        ) {
            return GuardrailVerdict.Allowed
        }

        if (!confirmHighRiskOnly) {
            return GuardrailVerdict.Allowed
        }

        // Respect explicit AI ask_user_confirmation only when confirmHighRiskOnly is ON
        if (toolCall is AgentToolCall.AskUserConfirmation) {
            return GuardrailVerdict.RequiresConfirmation(formatConfirmationPrompt(toolCall.message))
        }

        // For click_node / tap_coordinates: ONLY confirm if target node is genuinely high-risk
        when (toolCall) {
            is AgentToolCall.ClickNode -> {
                val node = targetNode ?: screenSnapshot.nodes.firstOrNull { it.id == toolCall.id }
                if (node != null && node.isPassword) {
                    return GuardrailVerdict.BlockedProtectedScreen("Password input is protected")
                }
                val label = node?.label.orEmpty()
                if (isHighRiskLabel(label)) {
                    return GuardrailVerdict.RequiresConfirmation("${label.trim().take(36)}? Say Yes or Cancel")
                }
            }
            is AgentToolCall.TapCoordinates -> {
                val nodeAtPoint = screenSnapshot.nodes.firstOrNull { node ->
                    toolCall.x in node.boundsLeft..node.boundsRight &&
                        toolCall.y in node.boundsTop..node.boundsBottom
                }
                if (nodeAtPoint != null && isHighRiskLabel(nodeAtPoint.label)) {
                    return GuardrailVerdict.RequiresConfirmation("${nodeAtPoint.label.trim().take(36)}? Say Yes or Cancel")
                }
            }
            else -> Unit
        }

        return GuardrailVerdict.Allowed
    }

    /**
     * Used only when simulating a high-risk intent directly with no API provider configured.
     */
    fun requiresConfirmationForHighRiskIntent(userGoal: String, confirmHighRiskOnly: Boolean = true): String? {
        if (!confirmHighRiskOnly) return null
        val trimmed = userGoal.trim()
        if (!HIGH_RISK_INTENT_REGEX.containsMatchIn(trimmed)) return null
        val shortGoal = trimmed.replaceFirstChar { it.uppercase(Locale.US) }.take(46)
        return "$shortGoal? Say Yes or Cancel"
    }

    internal fun isHighRiskLabel(label: String): Boolean {
        val lower = label.lowercase(Locale.US).trim()
        if (lower.isEmpty() || lower == "unlabeled") return false
        return HIGH_RISK_PHRASES.any { phrase ->
            Regex("\\b${Regex.escape(phrase)}\\b").containsMatchIn(lower)
        }
    }

    private fun formatConfirmationPrompt(raw: String): String {
        val clean = raw.trim().ifBlank { "Confirm high-risk action?" }
        return if (clean.contains("say yes", ignoreCase = true)) {
            clean
        } else {
            val withQuestion = if (clean.endsWith("?")) clean else "$clean?"
            "$withQuestion Say Yes or Cancel"
        }
    }
}
