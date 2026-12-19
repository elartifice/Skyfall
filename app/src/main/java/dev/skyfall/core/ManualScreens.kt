package dev.skyfall.core

/** Keep permissions, installation and the assistant's own controls under direct user control. */
object ManualScreens {
    const val MESSAGE = "Please use the screen yourself for this step."
    private val protected = setOf(
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.systemui", "com.google.android.gms", "com.android.vending",
        "com.android.managedprovisioning", "com.android.intentresolver",
        "com.android.documentsui", "com.google.android.documentsui",
    )

    fun isSystemPrompt(pkg: String): Boolean = pkg in protected ||
        pkg.endsWith(".permissioncontroller") || pkg.endsWith(".packageinstaller")

    fun manualControl(node: UiNode): Boolean {
        if (isSystemPrompt(node.packageName)) return true
        if (node.packageName != "com.android.settings") return false
        // Navigation through Settings remains available, but switches and approval
        // dialogs require a human tap. Android uses button1 for positive actions.
        return node.role == "switch" || node.resourceId in setOf("button1", "allow_button", "switch_widget") ||
            listOf(node.text, node.contentDescription).any {
                it.trim().lowercase() in setOf("allow", "allow from this source", "install", "install anyway",
                    "allow restricted settings", "permitir", "instalar", "aceptar")
            }
    }
}
