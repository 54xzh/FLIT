package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.rikkahub.data.model.normalizeWorkspaceCwd
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.db.entity.toolDefaultNeedsApproval

private const val SANDBOX_MAX_TIMEOUT_SECONDS = 600L

suspend fun createSandboxWorkspaceTools(
    workspaceId: String,
    workspaceRepository: WorkspaceRepository,
    conversationId: String? = null,
    enableConversationUploads: Boolean = true,
    defaultCwd: String = "",
): List<Tool> {
    val overrides = workspaceRepository.getById(workspaceId)?.toolApprovalOverrides().orEmpty()
    fun approval(name: String): Boolean = overrides[name] ?: toolDefaultNeedsApproval(name)
    // 无会话上下文（如定时任务）时不会挂载 /upload，描述里不宣传它，避免模型调用后报错
    val hasUploads = enableConversationUploads && !conversationId.isNullOrBlank()
    val normalizedDefaultCwd = normalizeWorkspaceCwd(defaultCwd).orEmpty()
    return listOf(
        sandboxReadTool(workspaceId, workspaceRepository, conversationId, hasUploads, normalizedDefaultCwd, ::approval),
        sandboxWriteTool(workspaceId, workspaceRepository, normalizedDefaultCwd, ::approval),
        sandboxEditTool(workspaceId, workspaceRepository, normalizedDefaultCwd, ::approval),
        sandboxShellTool(workspaceId, workspaceRepository, conversationId.takeIf { hasUploads }, normalizedDefaultCwd, ::approval),
    )
}

internal fun sandboxCwdSystemPromptNote(defaultCwd: String): String {
    val normalized = normalizeWorkspaceCwd(defaultCwd).orEmpty()
    if (normalized.isEmpty()) return ""
    val absolute = "/workspace/$normalized"
    return """
### active working directory
- The active working directory is `$absolute`.
- `sandbox_shell` starts in `$absolute` when `cwd` is omitted.
- Read, edit, and save new deliverables under `$absolute` by default instead of creating a new folder at the `/workspace` root, unless the user explicitly asks for another location.
- Still pass full `/workspace/...` absolute paths to sandbox file tools and use `[file name]($absolute/...)` Markdown links for files here.
""".trimIndent()
}

private fun sandboxCwdPromptVariables(defaultCwd: String): Map<String, String> = mapOf(
    SANDBOX_CWD_NOTE_VARIABLE to sandboxCwdSystemPromptNote(defaultCwd),
)

private fun sandboxRenderedSystemPrompt(defaultCwd: String): String =
    renderToolSystemPromptTemplate(
        template = SANDBOX_WORKSPACE_SYSTEM_PROMPT_TEMPLATE,
        variables = sandboxCwdPromptVariables(defaultCwd),
    )

private fun sandboxReadTool(
    id: String,
    repository: WorkspaceRepository,
    conversationId: String?,
    hasUploads: Boolean,
    defaultCwd: String,
    approval: (String) -> Boolean,
) = Tool(
    name = "sandbox_read_file",
    description = "Read a UTF-8 file or a JPEG, PNG, GIF, or WebP image (up to 8 MiB) in the persistent sandbox. The path must be absolute under /workspace" +
        if (hasUploads) ", or under /upload for files the user uploaded in this conversation." else ".",
    parameters = {
        InputSchema.Obj(properties = buildJsonObject { putSandboxPath(required = true) }, required = listOf("path"))
    },
    requiresUserApproval = approval("sandbox_read_file"),
    isConcurrencySafe = true,
    systemPrompt = { _, _ -> sandboxRenderedSystemPrompt(defaultCwd) },
    systemPromptVariables = { _, _ -> sandboxCwdPromptVariables(defaultCwd) },
    execute = { args ->
        val path = args.jsonObject.sandboxReadPath("path", hasUploads)
        val relativePath = path.removePrefix("/workspace/").removePrefix("/workspace")
        val sourceName = path.substringAfterLast('/').ifBlank { "image" }
        runCatching {
            val bytes = repository.readSandboxFileBytes(
                id = id,
                path = if (path.startsWith("/upload")) path else relativePath,
                conversationId = conversationId.takeIf { hasUploads },
                maxBytes = WORKSPACE_TOOL_IMAGE_MAX_BYTES,
            )
            val imageType = detectWorkspaceImageType(bytes)
            when {
                imageType != null -> {
                    val image = repository.persistToolResultImage(
                        conversationId = conversationId,
                        fileName = sourceName,
                        mimeType = imageType.mimeType,
                        bytes = bytes,
                    ) ?: return@runCatching workspaceToolImageError(
                        path,
                        "image_materialization_failed",
                        "Failed to prepare the image for this conversation: $path",
                    )
                    buildJsonObject {
                        put("ok", true)
                        put("path", path)
                        put("kind", "image")
                        put("mime_type", imageType.mimeType)
                        put("bytes", bytes.size)
                    }.withToolResultImages(listOf(image))
                }

                isWorkspaceImageFileName(sourceName) -> workspaceToolImageError(
                    path,
                    "unsupported_image_format",
                    "The image file is invalid or uses an unsupported format: $path",
                )

                else -> buildJsonObject {
                    put("path", path)
                    put("text", bytes.toString(Charsets.UTF_8))
                }
            }
        }.getOrElse { error ->
            if (isWorkspaceImageFileName(sourceName) && error.message?.contains("too large", ignoreCase = true) == true) {
                workspaceToolImageError(
                    path,
                    "image_too_large",
                    "Image is larger than the 8 MiB limit: $path",
                )
            } else {
                buildJsonObject {
                    put("ok", false)
                    put("path", path)
                    put("error", error.message ?: "Failed to read file: $path")
                }
            }
        }
    },
)

private fun sandboxWriteTool(
    id: String,
    repository: WorkspaceRepository,
    defaultCwd: String,
    approval: (String) -> Boolean,
) = Tool(
    name = "sandbox_write_file",
    description = "Write a UTF-8 file in the persistent sandbox. The path must be absolute under /workspace.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                putSandboxPath(required = true)
                put("text", buildJsonObject { put("type", "string"); put("description", "UTF-8 content") })
                put("overwrite", buildJsonObject { put("type", "boolean"); put("description", "Overwrite an existing file; defaults to true. Use only for temporary/internal files or when the user explicitly asks to replace it; user-facing deliverables must be written to a new, descriptively named path.") })
            },
            required = listOf("path", "text"),
        )
    },
    requiresUserApproval = approval("sandbox_write_file"),
    systemPrompt = { _, _ -> sandboxRenderedSystemPrompt(defaultCwd) },
    systemPromptVariables = { _, _ -> sandboxCwdPromptVariables(defaultCwd) },
    execute = { args ->
        val params = args.jsonObject
        val path = params.sandboxPath("path")
        val text = params.string("text") ?: error("text is required")
        val overwrite = params["overwrite"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true
        val entry = repository.writeSandboxText(id, path.relativeSandboxPath(), text, overwrite)
        buildJsonObject { put("path", "/workspace/${entry.path}"); put("size_bytes", entry.sizeBytes); put("updated_at", entry.updatedAt) }
    },
)

private fun sandboxEditTool(
    id: String,
    repository: WorkspaceRepository,
    defaultCwd: String,
    approval: (String) -> Boolean,
) = Tool(
    name = "sandbox_edit_file",
    description = "Make a precise replacement in a UTF-8 sandbox file. The path must be absolute under /workspace.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                putSandboxPath(required = true)
                put("old_text", buildJsonObject { put("type", "string") })
                put("new_text", buildJsonObject { put("type", "string") })
                put("replace_all", buildJsonObject { put("type", "boolean") })
            },
            required = listOf("path", "old_text", "new_text"),
        )
    },
    requiresUserApproval = approval("sandbox_edit_file"),
    systemPrompt = { _, _ -> sandboxRenderedSystemPrompt(defaultCwd) },
    systemPromptVariables = { _, _ -> sandboxCwdPromptVariables(defaultCwd) },
    execute = { args ->
        val params = args.jsonObject
        val path = params.sandboxPath("path")
        val oldText = params.string("old_text") ?: error("old_text is required")
        val newText = params.string("new_text") ?: error("new_text is required")
        require(oldText.isNotEmpty()) { "old_text must not be empty" }
        val replaceAll = params["replace_all"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
        val relative = path.relativeSandboxPath()
        val original = repository.readSandboxText(id, relative)
        val occurrences = original.windowed(oldText.length, 1).count { it == oldText }
        require(occurrences > 0) { "old_text was not found" }
        require(replaceAll || occurrences == 1) { "old_text occurs $occurrences times; use replace_all=true" }
        val updated = if (replaceAll) original.replace(oldText, newText) else original.replaceFirst(oldText, newText)
        val entry = repository.writeSandboxText(id, relative, updated, overwrite = true)
        buildJsonObject { put("path", path); put("replacements", if (replaceAll) occurrences else 1); put("size_bytes", entry.sizeBytes) }
    },
)

private fun sandboxShellTool(
    id: String,
    repository: WorkspaceRepository,
    conversationId: String?,
    defaultCwd: String,
    approval: (String) -> Boolean,
): Tool {
    val hasUploads = !conversationId.isNullOrBlank()
    val uploadNote = if (hasUploads) {
        "; /upload holds files the user uploaded in this conversation and must be treated as read-only input — never modify or delete files under it"
    } else {
        ""
    }
    val defaultAbsoluteCwd = if (defaultCwd.isEmpty()) "/workspace" else "/workspace/$defaultCwd"
    return Tool(
    name = "sandbox_shell",
    description = "Run a shell command in the sandbox Rootfs. /workspace, /skills and /tool_outputs are mounted and writable$uploadNote. Folders mounted from the phone under /workspace modify the original phone files. Always inspect the command before approving it.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("command", buildJsonObject { put("type", "string") })
                put("cwd", buildJsonObject { put("type", "string"); put("description", "Optional absolute /workspace path; defaults to $defaultAbsoluteCwd") })
                put("timeout", buildJsonObject { put("type", "integer"); put("description", "Seconds, default 30, max 600") })
            },
            required = listOf("command"),
        )
    },
    requiresUserApproval = approval("sandbox_shell"),
    systemPrompt = { _, _ -> sandboxRenderedSystemPrompt(defaultCwd) },
    systemPromptVariables = { _, _ -> sandboxCwdPromptVariables(defaultCwd) },
    execute = { args ->
        val params = args.jsonObject
        val command = params.string("command")?.takeIf { it.isNotBlank() } ?: error("command is required")
        val rawCwd = params["cwd"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val resolvedRelativeCwd = if (rawCwd.isBlank()) {
            repository.resolveEffectiveSandboxCwd(id, defaultCwd)
        } else {
            require(rawCwd == "/workspace" || rawCwd.startsWith("/workspace/")) { "cwd must be inside /workspace" }
            rawCwd.relativeSandboxPath()
        }
        val timeout = params["timeout"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.coerceIn(1, SANDBOX_MAX_TIMEOUT_SECONDS)?.times(1_000)
            ?: 30_000L
        val result = repository.executeSandboxCommand(
            id,
            command,
            resolvedRelativeCwd,
            timeout,
            conversationId = conversationId,
        )
        buildJsonObject {
            put("exit_code", result.exitCode)
            put("stdout", result.stdout)
            put("stderr", result.stderr)
            put("timed_out", result.timedOut)
            if (result.truncated) put("truncated", true)
            if (result.skippedMounts.isNotEmpty()) {
                put("skipped_mounts", buildJsonArray { result.skippedMounts.forEach(::add) })
            }
        }
    },
    )
}

private fun JsonObject.sandboxPath(name: String): String {
    val path = string(name)?.trim() ?: error("$name is required")
    require(path == "/workspace" || path.startsWith("/workspace/")) { "$name must be inside /workspace" }
    require(!path.contains('\u0000')) { "$name contains an invalid character" }
    return path
}

/** 读文件工具专用：除 /workspace 外还接受会话上传目录 /upload（写工具仍只允许 /workspace）。 */
private fun JsonObject.sandboxReadPath(name: String, hasUploads: Boolean): String {
    val path = string(name)?.trim() ?: error("$name is required")
    val allowed = path == "/workspace" || path.startsWith("/workspace/") ||
        (hasUploads && (path == "/upload" || path.startsWith("/upload/")))
    require(allowed) { "$name must be inside /workspace or /upload" }
    require(!path.contains('\u0000')) { "$name contains an invalid character" }
    return path
}

private fun String.relativeSandboxPath(): String = removePrefix("/workspace/").removePrefix("/workspace")
private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull

internal const val SANDBOX_WORKSPACE_SYSTEM_PROMPT_TEMPLATE = """
You are using a persistent Linux sandbox. Sandbox file tools accept absolute paths under /workspace, and sandbox_read_file also accepts /upload paths.
/upload contains the files the user uploaded in this conversation. It is read-only input: read files from it, but never modify or delete them, and put any outputs under /workspace.
If a task requires editing an uploaded file, first copy it into /workspace (e.g. cp /upload/report.docx /workspace/report.docx) and edit the copy there.
sandbox_read_file reads UTF-8 text and JPEG, PNG, GIF, or WebP images up to 8 MiB. If it reports that the current model does not support image input, explain the limitation instead of retrying the same image; the user can switch to an image-capable model and ask again.
Use sandbox_shell for commands. The shell can write /workspace, /skills and /tool_outputs; treat /upload as read-only even though the shell can see it.
Mounted phone folders under /workspace are live and writable; changes affect the original phone files.

When the user asks to receive, share, open, or save an existing regular file, use a normal Markdown link in the final answer: [file name](/workspace/relative/path).
/workspace/ is a logical workspace prefix, not a phone absolute path. Reference only existing regular files, never directories or nonexistent paths.
Do not output file://, content://, or system absolute paths for workspace files.

### deliverable versioning
- A Markdown workspace link does not copy the file into the conversation; it creates a live reference to the file path. When the user later opens or saves a referenced file, the app reads whatever is at that path at that moment.
- If you overwrite an existing file, every earlier reference to it silently starts showing the new content, and the user's previous version is gone everywhere at once.
- So when a change produces a file meant for the user (to send, share, open, or save), keep the existing file and write the changed result to a new file in the same directory.
- Name the new file after the change the user asked for, keeping the original base name and its language. Example: if the user asks to translate /workspace/report.pdf into English, write /workspace/report-english.pdf; if they ask to shorten /workspace/notes.docx, write /workspace/notes-shortened.docx.
- If that name is already taken, add a short distinguishing note (such as /workspace/report-english-revised.pdf) instead of overwriting either file.
- Do not delete previous versions unless the user explicitly asks.
- Temporary or internal files may still be overwritten when needed.

### folder organization
- When a task produces new files for the first time, put them in a new folder named after the task instead of the /workspace root (example: /workspace/travel-plan/itinerary.md, not /workspace/itinerary.md).
- Keep folder names short and descriptive; one level is usually enough.
- If the user specifies a path, follow it.
- Revised versions of an existing file stay in its current directory (see deliverable versioning); this rule is for new files.
- Temporary or internal scratch files may stay anywhere convenient.
{{$SANDBOX_CWD_NOTE_VARIABLE}}
"""

private fun kotlinx.serialization.json.JsonObjectBuilder.putSandboxPath(required: Boolean) {
    put("path", buildJsonObject {
        put("type", "string")
        put("description", "Absolute path inside /workspace")
    })
}
