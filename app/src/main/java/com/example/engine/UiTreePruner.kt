package com.example.engine

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.PrunedScreenSnapshot
import com.example.data.UiNodeSnapshot

/**
 * Aggressively prunes the Android AccessibilityNodeInfo hierarchy into a compact (<500 token)
 * representation containing only visible, clickable, or editable nodes with short numeric IDs.
 * Automatically detects and blocks protected PIN / password / biometric lock screens.
 */
object UiTreePruner {

    private const val MAX_NODES = 42
    private const val MAX_LABEL_CHARS = 38
    private const val MAX_REPRESENTATION_CHARS = 1850 // ~460 tokens (<500 tokens target)

    private val PROTECTED_KEYWORDS = listOf(
        "enter pin",
        "enter your pin",
        "enter password",
        "unlock device",
        "confirm your pin",
        "confirm your pattern",
        "verify it's you",
        "biometric",
        "use fingerprint",
        "face unlock",
        "sim pin"
    )

    private val PROTECTED_PACKAGES = setOf(
        "com.android.systemui.keyguard",
        "com.android.settings.password",
        "com.google.android.gms.auth.api.credentials"
    )

    fun captureAndPrune(
        context: Context,
        rootNode: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int
    ): PrunedScreenSnapshot {
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isKeyguardLocked == true) {
            return PrunedScreenSnapshot(
                packageName = "android.keyguard",
                isProtectedScreen = true,
                protectedReason = "Device lock screen is protected",
                nodes = emptyList(),
                compactRepresentation = "PROTECTED_SCREEN: Lock screen",
                estimatedTokens = 10
            )
        }

        if (rootNode == null) {
            return PrunedScreenSnapshot(
                packageName = "unknown",
                isProtectedScreen = false,
                nodes = emptyList(),
                compactRepresentation = "[]",
                estimatedTokens = 2
            )
        }

        val packageName = rootNode.packageName?.toString().orEmpty().ifBlank { "unknown" }
        if (PROTECTED_PACKAGES.any { packageName.startsWith(it, ignoreCase = true) }) {
            return PrunedScreenSnapshot(
                packageName = packageName,
                isProtectedScreen = true,
                protectedReason = "Protected PIN or credential screen",
                nodes = emptyList(),
                compactRepresentation = "PROTECTED_SCREEN: $packageName",
                estimatedTokens = 10
            )
        }

        var passwordFieldCount = 0
        var detectedProtectedHint: String? = null
        val collectedNodes = mutableListOf<UiNodeSnapshot>()
        val seenBounds = HashSet<String>()
        var nextId = 1

        fun traverse(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 28 || collectedNodes.size >= MAX_NODES) return
            if (!node.isVisibleToUser) return

            val viewId = node.viewIdResourceName.orEmpty().lowercase()
            val ownText = node.text?.toString()?.trim().orEmpty()
            val ownDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val combinedLower = "$ownText $ownDesc $viewId".lowercase()

            if (node.isPassword || viewId.contains("pinentry") || viewId.contains("lockpattern")) {
                passwordFieldCount++
            }
            if (detectedProtectedHint == null && PROTECTED_KEYWORDS.any { combinedLower.contains(it) }) {
                detectedProtectedHint = "Protected PIN/password prompt detected"
            }

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isOnScreen = rect.width() > 4 &&
                rect.height() > 4 &&
                rect.right > 0 &&
                rect.bottom > 0 &&
                (screenWidth <= 0 || rect.left < screenWidth) &&
                (screenHeight <= 0 || rect.top < screenHeight)

            val isInteractive = node.isClickable || node.isEditable || node.isCheckable || node.isFocusable && node.isEditable

            if (isOnScreen && isInteractive && !node.isPassword) {
                val boundsKey = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
                if (seenBounds.add(boundsKey)) {
                    val label = extractBestLabel(node).take(MAX_LABEL_CHARS)
                    val role = shortRole(node.className?.toString().orEmpty(), node.isEditable, node.isCheckable)
                    collectedNodes.add(
                        UiNodeSnapshot(
                            id = nextId++,
                            label = label.ifBlank { "unlabeled" },
                            role = role,
                            clickable = node.isClickable || node.isCheckable,
                            editable = node.isEditable,
                            boundsLeft = rect.left,
                            boundsTop = rect.top,
                            boundsRight = rect.right,
                            boundsBottom = rect.bottom,
                            isPassword = false
                        )
                    )
                }
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                val child = node.getChild(i) ?: continue
                traverse(child, depth + 1)
            }
        }

        traverse(rootNode, 0)

        if (detectedProtectedHint != null || (packageName == "com.android.systemui" && passwordFieldCount > 0)) {
            return PrunedScreenSnapshot(
                packageName = packageName,
                isProtectedScreen = true,
                protectedReason = detectedProtectedHint ?: "Protected system PIN/password screen",
                nodes = emptyList(),
                compactRepresentation = "PROTECTED_SCREEN: PIN/Password input blocked",
                estimatedTokens = 12
            )
        }

        val compact = buildCompactRepresentation(collectedNodes)
        val estimatedTokens = (compact.length / 4).coerceAtLeast(1)

        return PrunedScreenSnapshot(
            packageName = packageName,
            isProtectedScreen = false,
            nodes = collectedNodes,
            compactRepresentation = compact,
            estimatedTokens = estimatedTokens
        )
    }

    fun buildCompactRepresentation(nodes: List<UiNodeSnapshot>): String {
        if (nodes.isEmpty()) return "NO_LABELED_NODES"
        val sb = StringBuilder()
        for (node in nodes) {
            val flags = buildString {
                if (node.clickable) append("C")
                if (node.editable) append("E")
            }
            val cleanLabel = node.label.replace("\n", " ").replace("\"", "'").trim()
            val line = "${node.id}|${node.role}|$flags|\"$cleanLabel\"|[${node.boundsLeft},${node.boundsTop},${node.boundsRight},${node.boundsBottom}]\n"
            if (sb.length + line.length > MAX_REPRESENTATION_CHARS) {
                break
            }
            sb.append(line)
        }
        return sb.toString().trimEnd()
    }

    private fun extractBestLabel(node: AccessibilityNodeInfo): String {
        val directDesc = node.contentDescription?.toString()?.trim().orEmpty()
        if (directDesc.isNotBlank()) return directDesc

        val directText = node.text?.toString()?.trim().orEmpty()
        if (directText.isNotBlank()) return directText

        // Aggregate short label from immediate children of clickable containers
        val parts = mutableListOf<String>()
        fun collectChildText(current: AccessibilityNodeInfo, depth: Int) {
            if (depth > 3 || parts.size >= 2) return
            for (i in 0 until current.childCount) {
                val child = current.getChild(i) ?: continue
                if (!child.isVisibleToUser || child.isPassword) continue
                val t = child.contentDescription?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                    ?: child.text?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                if (!t.isNullOrBlank() && t !in parts) {
                    parts.add(t)
                } else {
                    collectChildText(child, depth + 1)
                }
            }
        }
        collectChildText(node, 0)
        if (parts.isNotEmpty()) return parts.joinToString(" ")

        val hint = node.hintText?.toString()?.trim().orEmpty()
        if (hint.isNotBlank()) return hint

        val resName = node.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ')?.trim().orEmpty()
        return resName
    }

    private fun shortRole(className: String, editable: Boolean, checkable: Boolean): String {
        if (editable) return "inp"
        val simple = className.substringAfterLast('.').lowercase()
        return when {
            simple.contains("button") -> "btn"
            simple.contains("edittext") -> "inp"
            simple.contains("switch") || simple.contains("toggle") -> "sw"
            simple.contains("check") || simple.contains("radio") -> "chk"
            simple.contains("image") -> "img"
            simple.contains("text") -> "txt"
            checkable -> "chk"
            else -> "el"
        }
    }
}
