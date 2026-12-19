package dev.skyfall.core

/** Some WhatsApp builds expose the empty composer's prompt as ordinary editable text. */
internal object WhatsAppComposer {
    private const val PACKAGE = "com.whatsapp"
    private val prompts = setOf("Message", "Mensaje")
    private val sendIds = setOf("send", "send_button", "send_target")

    data class Editor(val text: String, val hint: String, val start: Int, val end: Int)

    fun entry(nodes: List<UiNode>): UiNode? = nodes.singleOrNull { it.editable }?.takeIf {
        it.packageName == PACKAGE && it.resourceId == "entry" && it.enabled && it.className == "EditText"
    }

    /** Preserve the visible label. Only the exact value used for draft checks can be empty. */
    fun capture(nodes: List<UiNode>, editor: Editor): List<UiNode> {
        val field = entry(nodes) ?: return nodes
        if (field.inputValue != editor.text || emptyIndicator(nodes, editor) == null) return nodes
        return nodes.map { if (it === field) field.copy(inputValue = "") else it }
    }

    /** Return the separate control to refresh immediately before ACTION_SET_TEXT. */
    fun emptyIndicator(nodes: List<UiNode>, editor: Editor): UiNode? {
        if (editor.text !in prompts || editor.hint.isNotEmpty() || editor.start != -1 || editor.end != -1) return null
        val field = entry(nodes) ?: return null
        if (field.text != editor.text || field.bounds.isEmpty ||
            nodes.any { it.packageName != PACKAGE || it.windowId != field.windowId ||
                it.resourceId in sendIds || it.clickable && !it.editable && it.label in setOf("Send", "Enviar") }) return null
        val header = nodes.singleOrNull { it.resourceId == "conversation_contact_name" } ?: return null
        if (!ChatTargets.matchesThread(header.label, nodes)) return null
        return nodes.singleOrNull { it.resourceId == "voice_note_btn" }?.takeIf {
            it.enabled && !it.editable && it.className == "ImageButton" && !it.bounds.isEmpty &&
                it.bounds.top < field.bounds.bottom && field.bounds.top < it.bounds.bottom &&
                (it.bounds.left >= field.bounds.right || it.bounds.right <= field.bounds.left)
        }
    }

    /** Sending the literal word “Message” needs positive evidence that it is a real draft. */
    fun canSend(nodes: List<UiNode>, editor: Editor): Boolean {
        val field = entry(nodes) ?: return false
        if (field.inputValue.isBlank() || editor.text != field.inputValue ||
            nodes.any { it.resourceId == "voice_note_btn" }) return false
        return editor.text !in prompts || editor.hint == editor.text &&
            editor.start in 0..editor.text.length && editor.end in 0..editor.text.length
    }

    fun needsReadback(text: String) = text in prompts
}
