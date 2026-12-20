package com.elsa.ai.control

/** Decides, in code rather than by the model, when a screen action needs the user's approval. */
object SafetyPolicy {
    private val words = Regex(
        "\\b(send|pay|buy|purchase|order|checkout|delete|remove|erase|clear|reset|format|uninstall|install|allow|grant|" +
        "confirm|accept|agree|transfer|withdraw|submit|post|publish|share|call|subscribe|password|sign out|log ?out|ok|yes|continue)\\b|" +
        "भेज|भुगतान|खरीद|हटा|मिटा|अनुमति|بھیج|ادائیگی|خرید|حذف|مٹا|اجازت",
        RegexOption.IGNORE_CASE)
    private val packages = Regex("settings|packageinstaller|permissioncontroller|vending|bank|pay|wallet|cash|paisa|upi|money", RegexOption.IGNORE_CASE)

    fun isSensitive(label: String, packageName: String, toggle: Boolean): Boolean =
        toggle || label.isBlank() || words.containsMatchIn(label) || packages.containsMatchIn(packageName)
}
