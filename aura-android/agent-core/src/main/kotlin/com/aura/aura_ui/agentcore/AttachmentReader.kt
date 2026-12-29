package com.aura.aura_ui.agentcore

import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reads what the user attached, for the model.
 *
 * - Contract: every call is safe on any thread and returns null rather than throwing. [image]
 *   gives the same bytes every call, so a replayed picture keeps the prompt cache.
 * - Why an interface: decoding pictures and PDFs is the platform's work (`AndroidAttachmentReader`
 *   in `:app`, `DesktopAttachmentReader` in `:desktop`).
 */
interface AttachmentReader {
    /** The picture as JPEG, small enough for a model. */
    suspend fun image(file: Attachment): ByteArray?

    /** The text in a picture, "" when there is none, null when it cannot be read. */
    suspend fun ocr(file: Attachment): String?

    /** [WINDOW] characters of the attachment's text from [offset], or null when it has no text AURA can read. */
    suspend fun text(file: Attachment, offset: Int = 0): DocChunk?

    companion object {
        const val WINDOW = 20_000
        const val PDF = "application/pdf"
    }
}

/**
 * `read_attachment`: the next window of a file attached in the current chat.
 * - Contract: resolves [name] only among the turn's own chat's attachments, so a model cannot
 *   reach another chat's files. The result is fenced FILE text and taints the turn.
 */
fun attachmentTools(reader: AttachmentReader, threads: ThreadStore): List<NativeTool> = listOf(
    NativeTool(
        ToolSpec(
            ai.koog.agents.core.tools.ToolDescriptor(
                name = "read_attachment",
                description = "Read more of a file the user attached in this chat (PDF, Word, Excel or text). Returns up to " +
                    "20,000 characters of its text starting at offset, and the total length. Use it only when the excerpt in " +
                    "the chat stops before the part the user asks about.",
                requiredParameters = listOf(
                    ai.koog.agents.core.tools.ToolParameterDescriptor(
                        "name",
                        "The attached file's name, exactly as shown in the chat.",
                        ai.koog.agents.core.tools.ToolParameterType.String,
                    ),
                ),
                optionalParameters = listOf(
                    ai.koog.agents.core.tools.ToolParameterDescriptor(
                        "offset",
                        "The character to start from. Default 0. To continue, pass the number of characters you have already seen.",
                        ai.koog.agents.core.tools.ToolParameterType.Integer,
                    ),
                ),
            ),
            ToolRisk.READ,
            ToolOrigin.NATIVE,
            ToolHub.CORE,
            resultOrigin = Origin.FILE,
        ),
    ) { args, turn ->
        val name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val offset = args["offset"]?.jsonPrimitive?.intOrNull ?: 0
        val files = threads.attachments(turn.threadId).filterNot { it.isImage }
        val file = files.lastOrNull { it.displayName == name } ?: files.lastOrNull { it.displayName.equals(name, ignoreCase = true) }
        val chunk = file?.let { reader.text(it, offset) }
        when {
            file == null -> SourceResult(
                "No file named \"$name\" is attached in this chat. Attached: ${files.joinToString { it.displayName }.ifBlank { "none" }}.",
                isError = true,
            )
            chunk == null -> SourceResult("\"$name\" has no text AURA can read.", isError = true)
            else -> SourceResult(
                "Characters ${chunk.offset + 1} to ${chunk.end} of ${chunk.total ?: "more than ${chunk.end}"}:\n${chunk.text}" +
                    if (chunk.more) "" else "\n[end of file]",
            )
        }
    },
)
