package com.scout.notifier.voice

import android.content.Context
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.data.model.CompiledWatcherSpec
import com.scout.notifier.data.model.NoiseThreshold
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherMode
import com.scout.notifier.data.prefs.SettingsStore
import com.scout.notifier.data.repository.ScoutRepository
import com.scout.notifier.ui.util.UiFormatters
import com.scout.notifier.widget.ScoutWidgetUpdater
import com.scout.notifier.worker.WorkScheduler
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class VoiceToolExecutionResult(
    val responseJson: JsonObject,
    val actionSummaryChip: String? = null,
    val createdWatcherId: Long? = null
)

class ScoutVoiceToolExecutor(
    private val appContext: Context,
    private val repository: ScoutRepository,
    private val settingsStore: SettingsStore
) {

    suspend fun executeTool(
        name: String,
        args: JsonObject,
        recentTranscript: List<ChatMessage> = emptyList()
    ): VoiceToolExecutionResult {
        return runCatching {
            val result = when (name) {
                TOOL_GET_RECENT_FINDINGS -> handleGetRecentFindings(args)
                TOOL_LIST_WATCHES -> handleListWatches(args)
                TOOL_CREATE_WATCH -> handleCreateWatch(args, recentTranscript)
                TOOL_UPDATE_WATCH -> handleUpdateWatch(args)
                TOOL_SET_WATCH_ACTIVE -> handleSetWatchActive(args)
                TOOL_DELETE_WATCH -> handleDeleteWatch(args)
                TOOL_TRIGGER_WATCH_CHECK -> handleTriggerWatchCheck(args)
                TOOL_MARK_FINDINGS_READ -> handleMarkFindingsRead()
                else -> VoiceToolExecutionResult(
                    responseJson = buildJsonObject {
                        put("status", "error")
                        put("message", "Unknown tool: $name")
                    }
                )
            }
            if (name != TOOL_GET_RECENT_FINDINGS && name != TOOL_LIST_WATCHES) {
                ScoutWidgetUpdater.enqueueRefreshAll(appContext)
            }
            result
        }.getOrElse { err ->
            VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "error")
                    put("message", err.message ?: "Tool execution failed")
                }
            )
        }
    }

    private suspend fun handleGetRecentFindings(args: JsonObject): VoiceToolExecutionResult {
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 5).coerceIn(1, 15)
        val unreadOnly = args["unread_only"]?.jsonPrimitive?.booleanOrNull ?: false

        val allInbox = repository.observeInboxAlerts().first()
        val unreadTotal = allInbox.count { !it.alert.isRead }
        val filtered = if (unreadOnly) {
            allInbox.filter { !it.alert.isRead }
        } else {
            allInbox
        }.take(limit)

        val response = buildJsonObject {
            put("status", "ok")
            put("total_inbox_count", allInbox.size)
            put("unread_count", unreadTotal)
            putJsonArray("findings") {
                filtered.forEach { item ->
                    add(
                        buildJsonObject {
                            put("alert_id", item.alert.id)
                            put("watch_title", item.watcherTitle)
                            put("title", item.alert.title)
                            put("summary", item.alert.summary)
                            put("source", item.alert.sourceName)
                            put("confidence", item.alert.confidence)
                            put("is_read", item.alert.isRead)
                            put("when", UiFormatters.formatRelativeTime(item.alert.createdAt, "Just now"))
                        }
                    )
                }
            }
        }
        return VoiceToolExecutionResult(
            responseJson = response,
            actionSummaryChip = "Checked inbox (${filtered.size} findings, $unreadTotal unread)"
        )
    }

    private suspend fun handleListWatches(args: JsonObject): VoiceToolExecutionResult {
        val filter = args["filter"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "all"
        val all = repository.observeAllWatchers().first()
        val filtered = when (filter) {
            "active" -> all.filter { it.isActive }
            "paused" -> all.filter { !it.isActive }
            else -> all
        }

        val response = buildJsonObject {
            put("status", "ok")
            put("total_count", all.size)
            put("active_count", all.count { it.isActive })
            put("global_pause", settingsStore.getSnapshot().globalPause)
            putJsonArray("watches") {
                filtered.take(20).forEach { w ->
                    add(
                        buildJsonObject {
                            put("id", w.id)
                            put("title", w.title)
                            put("summary", w.summary)
                            put("criteria", w.criteria)
                            put("is_active", w.isActive)
                            put("search_type", w.searchType)
                            put("check_frequency_hours", w.checkFrequencyHours)
                            put("confirmed_only", w.noiseThreshold == NoiseThreshold.CONFIRMED_ONLY)
                            put("one_shot", w.mode == WatcherMode.ONE_SHOT)
                            put("last_checked", UiFormatters.formatRelativeTime(w.lastCheckedAt, "Never"))
                        }
                    )
                }
            }
        }
        return VoiceToolExecutionResult(
            responseJson = response,
            actionSummaryChip = "Listed ${filtered.size} watches"
        )
    }

    private suspend fun handleCreateWatch(
        args: JsonObject,
        recentTranscript: List<ChatMessage>
    ): VoiceToolExecutionResult {
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val criteria = args["criteria"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isEmpty() && criteria.isEmpty()) {
            return VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "error")
                    put("message", "Missing title or criteria for new watch.")
                }
            )
        }

        val targetUrl = args["target_url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val isMarketplace = targetUrl != null
        val defaultHours = if (isMarketplace) 2 else 6
        val frequencyHours = (args["check_frequency_hours"]?.jsonPrimitive?.intOrNull ?: defaultHours)
            .coerceIn(1, 168)
        val confirmedOnly = args["confirmed_only"]?.jsonPrimitive?.booleanOrNull ?: true
        val oneShot = args["one_shot"]?.jsonPrimitive?.booleanOrNull ?: false

        val cleanTitle = title.ifEmpty { criteria.take(48) }
        val cleanCriteria = criteria.ifEmpty { cleanTitle }

        val spec = CompiledWatcherSpec(
            title = cleanTitle,
            summary = cleanCriteria,
            searchType = if (isMarketplace) SearchType.MARKETPLACE else SearchType.NEWS,
            targetUrl = targetUrl,
            checkFrequencyHours = frequencyHours,
            criteria = cleanCriteria,
            noiseThreshold = if (confirmedOnly) NoiseThreshold.CONFIRMED_ONLY else NoiseThreshold.ALL_RELEVANT,
            mode = if (oneShot) WatcherMode.ONE_SHOT else WatcherMode.CONTINUOUS
        )

        val historyToStore = recentTranscript.ifEmpty {
            listOf(
                ChatMessage(role = ChatMessage.ROLE_USER, text = "Voice watch: $cleanCriteria"),
                ChatMessage(role = ChatMessage.ROLE_MODEL, text = "Created watch: $cleanTitle")
            )
        }

        val newId = repository.createWatcherFromCompiledSpec(
            spec = spec,
            conversation = historyToStore
        )

        if (!settingsStore.getSnapshot().globalPause) {
            WorkScheduler.schedulePeriodicWatcherSweep(appContext)
            WorkScheduler.triggerImmediateCheck(appContext, newId, forceManual = false)
        }

        return VoiceToolExecutionResult(
            responseJson = buildJsonObject {
                put("status", "created")
                put("watcher_id", newId)
                put("title", cleanTitle)
                put("check_frequency_hours", frequencyHours)
                put("confirmed_only", confirmedOnly)
                put("one_shot", oneShot)
            },
            actionSummaryChip = "Watch created: $cleanTitle",
            createdWatcherId = newId
        )
    }

    private suspend fun handleUpdateWatch(args: JsonObject): VoiceToolExecutionResult {
        val query = args["query_or_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val target = findMatchingWatcher(query)
            ?: return VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "not_found")
                    put("message", "No watch matched '$query'.")
                }
            )

        val newTitle = args["new_title"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() } ?: target.title
        val newCriteria = args["new_criteria"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() } ?: target.criteria
        val newHours = args["check_frequency_hours"]?.jsonPrimitive?.intOrNull
            ?.coerceIn(1, 168) ?: target.checkFrequencyHours
        val confirmedOnly = args["confirmed_only"]?.jsonPrimitive?.booleanOrNull
        val oneShot = args["one_shot"]?.jsonPrimitive?.booleanOrNull

        val updated = target.copy(
            title = newTitle,
            summary = newCriteria,
            criteria = newCriteria,
            checkFrequencyHours = newHours,
            noiseThreshold = when (confirmedOnly) {
                true -> NoiseThreshold.CONFIRMED_ONLY
                false -> NoiseThreshold.ALL_RELEVANT
                null -> target.noiseThreshold
            },
            mode = when (oneShot) {
                true -> WatcherMode.ONE_SHOT
                false -> WatcherMode.CONTINUOUS
                null -> target.mode
            }
        )
        repository.updateWatcher(updated)

        return VoiceToolExecutionResult(
            responseJson = buildJsonObject {
                put("status", "updated")
                put("watcher_id", updated.id)
                put("title", updated.title)
                put("check_frequency_hours", updated.checkFrequencyHours)
            },
            actionSummaryChip = "Updated watch: ${updated.title}"
        )
    }

    private suspend fun handleSetWatchActive(args: JsonObject): VoiceToolExecutionResult {
        val query = args["query_or_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val isActive = args["is_active"]?.jsonPrimitive?.booleanOrNull ?: true

        if (query.equals("all", ignoreCase = true)) {
            settingsStore.setGlobalPause(!isActive)
            if (isActive) {
                WorkScheduler.schedulePeriodicWatcherSweep(appContext, replaceExisting = true)
            } else {
                WorkScheduler.cancelPeriodicWatcherSweep(appContext)
            }
            return VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "ok")
                    put("scope", "all")
                    put("is_active", isActive)
                },
                actionSummaryChip = if (isActive) "Resumed all background checks" else "Paused all background checks"
            )
        }

        val target = findMatchingWatcher(query)
            ?: return VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "not_found")
                    put("message", "No watch matched '$query'.")
                }
            )

        repository.setWatcherActive(target.id, isActive)
        if (isActive && !settingsStore.getSnapshot().globalPause) {
            WorkScheduler.schedulePeriodicWatcherSweep(appContext)
        }

        return VoiceToolExecutionResult(
            responseJson = buildJsonObject {
                put("status", "ok")
                put("watcher_id", target.id)
                put("title", target.title)
                put("is_active", isActive)
            },
            actionSummaryChip = if (isActive) "Resumed: ${target.title}" else "Paused: ${target.title}"
        )
    }

    private suspend fun handleDeleteWatch(args: JsonObject): VoiceToolExecutionResult {
        val query = args["query_or_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val target = findMatchingWatcher(query)
            ?: return VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "not_found")
                    put("message", "No watch matched '$query'.")
                }
            )

        repository.deleteWatcher(target.id)
        return VoiceToolExecutionResult(
            responseJson = buildJsonObject {
                put("status", "deleted")
                put("deleted_title", target.title)
            },
            actionSummaryChip = "Deleted watch: ${target.title}"
        )
    }

    private suspend fun handleTriggerWatchCheck(args: JsonObject): VoiceToolExecutionResult {
        val query = args["query_or_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty() || query.equals("all", ignoreCase = true)) {
            val active = repository.getActiveWatchers()
            active.forEach { w ->
                WorkScheduler.triggerImmediateCheck(appContext, w.id, forceManual = true)
            }
            return VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "queued")
                    put("checked_count", active.size)
                },
                actionSummaryChip = "Queued check for ${active.size} active watches"
            )
        }

        val target = findMatchingWatcher(query)
            ?: return VoiceToolExecutionResult(
                responseJson = buildJsonObject {
                    put("status", "not_found")
                    put("message", "No watch matched '$query'.")
                }
            )

        WorkScheduler.triggerImmediateCheck(appContext, target.id, forceManual = true)
        return VoiceToolExecutionResult(
            responseJson = buildJsonObject {
                put("status", "queued")
                put("watcher_id", target.id)
                put("title", target.title)
            },
            actionSummaryChip = "Checking now: ${target.title}"
        )
    }

    private suspend fun handleMarkFindingsRead(): VoiceToolExecutionResult {
        repository.markAllAlertsRead()
        return VoiceToolExecutionResult(
            responseJson = buildJsonObject {
                put("status", "ok")
                put("marked_all_read", true)
            },
            actionSummaryChip = "Marked all findings as read"
        )
    }

    private suspend fun findMatchingWatcher(queryOrId: String): WatcherEntity? {
        if (queryOrId.isBlank()) return null
        val all = repository.observeAllWatchers().first()
        val numericId = queryOrId.toLongOrNull()
        if (numericId != null) {
            all.firstOrNull { it.id == numericId }?.let { return it }
        }
        val needle = queryOrId.lowercase()
        all.firstOrNull { it.title.lowercase() == needle }?.let { return it }
        all.firstOrNull { it.title.lowercase().contains(needle) }?.let { return it }
        all.firstOrNull { needle.contains(it.title.lowercase()) && it.title.length >= 4 }?.let { return it }
        return all.firstOrNull { it.criteria.lowercase().contains(needle) }
    }

    companion object {
        const val TOOL_GET_RECENT_FINDINGS = "get_recent_findings"
        const val TOOL_LIST_WATCHES = "list_watches"
        const val TOOL_CREATE_WATCH = "create_watch"
        const val TOOL_UPDATE_WATCH = "update_watch"
        const val TOOL_SET_WATCH_ACTIVE = "set_watch_active"
        const val TOOL_DELETE_WATCH = "delete_watch"
        const val TOOL_TRIGGER_WATCH_CHECK = "trigger_watch_check"
        const val TOOL_MARK_FINDINGS_READ = "mark_findings_read"

        val LIVE_VOICE_SYSTEM_PROMPT = buildLiveVoiceSystemPrompt("auto")

        fun buildLiveVoiceSystemPrompt(voiceLanguageCode: String): String {
            val langOption = VoiceLanguageOption.fromCode(voiceLanguageCode)
            val languageDirective = when (langOption) {
                VoiceLanguageOption.AUTO ->
                    "- AUTO LANGUAGE DETECTION: Always reply in the EXACT same language the user speaks to you. Distinguish Scandinavian languages carefully: if the user speaks Norwegian (e.g. 'varsle meg', 'når', 'ikke', 'jeg', 'nye', 'søk'), reply strictly in Norwegian Bokmål (nb-NO) — do NOT reply in Swedish."
                VoiceLanguageOption.NORWEGIAN ->
                    "- STRICT LANGUAGE LOCK: Norwegian Bokmål (nb-NO) ONLY. Interpret ALL user speech strictly as Norwegian (even if a word sounds similar to Swedish or Danish) and ALWAYS speak your reply 100% in natural Norwegian Bokmål (nb-NO). NEVER reply in Swedish (sv-SE) or Danish (da-DK), and NEVER use Swedish words or spelling (such as 'jag', 'inte', 'bevaka', 'skapa', 'hittade', 'uppdateringar', 'några')."
                VoiceLanguageOption.SWEDISH ->
                    "- STRICT LANGUAGE LOCK: Swedish (sv-SE) ONLY. Interpret ALL user speech strictly as Swedish and ALWAYS speak your reply 100% in natural Swedish (sv-SE). Never mix in Norwegian or Danish words."
                VoiceLanguageOption.DANISH ->
                    "- STRICT LANGUAGE LOCK: Danish (da-DK) ONLY. Interpret ALL user speech strictly as Danish and ALWAYS speak your reply 100% in natural Danish (da-DK). Never mix in Swedish or Norwegian words."
                else ->
                    "- STRICT LANGUAGE LOCK: ${langOption.englishLanguageName} (${langOption.code}) ONLY. Interpret ALL user speech strictly as ${langOption.englishLanguageName} and ALWAYS speak your reply 100% in natural ${langOption.englishLanguageName}."
            }

            return """
                You are Scout Live, the real-time voice assistant built into the Scout Android app (a silent-by-default custom AI notifier).
                SPEAKING STYLE & LANGUAGE:
                $languageDirective
                - Sound warm, sharp, and concise like Gemini Live on mobile: 1 to 2 short spoken sentences per turn. Never recite markdown formatting, asterisks, bullet symbols, or raw URLs aloud.
                DATABASE & TOOL RULES:
                - You have live tools to create watches (`create_watch`), update existing watches (`update_watch`), list watches (`list_watches`), inspect recent findings (`get_recent_findings`), pause/resume watches (`set_watch_active`), delete watches (`delete_watch`), run immediate checks (`trigger_watch_check`), and mark findings read (`mark_findings_read`).
                - Whenever you call `create_watch` or `update_watch`, ALWAYS write the `title` and `criteria` fields in 100% clear English (preserving exact product names, proper nouns, prices, currencies, and URLs).
                - When the user asks to monitor or get notified about a topic and their intent is reasonably clear, call `create_watch` immediately using sensible defaults (`confirmed_only = true`, `check_frequency_hours = 6` for news) and give one short spoken confirmation sentence (the voice session will close automatically right after your confirmation).
            """.trimIndent()
        }

        fun buildToolsJsonArray(): JsonArray = buildJsonArray {
            add(
                buildJsonObject {
                    put("functionDeclarations", buildFunctionDeclarations())
                }
            )
        }

        fun buildFunctionDeclarations(): JsonArray = buildJsonArray {
            add(
                buildJsonObject {
                    put("name", TOOL_CREATE_WATCH)
                    put(
                        "description",
                        "Create and activate a new background Scout watch for news, releases, or a marketplace URL. Write title and criteria in clear English."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("title") {
                                put("type", "STRING")
                                put("description", "Short English title of what to monitor (e.g. 'GTA 6 PC Release Date').")
                            }
                            putJsonObject("criteria") {
                                put("type", "STRING")
                                put("description", "Clear English condition that must be met before notifying the user.")
                            }
                            putJsonObject("check_frequency_hours") {
                                put("type", "INTEGER")
                                put("description", "Check interval in hours (1 to 168). Default 6 for news, 2 for marketplace, 24 for daily.")
                            }
                            putJsonObject("confirmed_only") {
                                put("type", "BOOLEAN")
                                put("description", "True to ignore rumors/leaks and notify only on official/confirmed updates.")
                            }
                            putJsonObject("one_shot") {
                                put("type", "BOOLEAN")
                                put("description", "True for a single milestone event that pauses once matched; false for ongoing updates.")
                            }
                            putJsonObject("target_url") {
                                put("type", "STRING")
                                put("description", "Optional marketplace or store search URL if provided.")
                            }
                        }
                        put("required", JsonArray(listOf(JsonPrimitive("title"), JsonPrimitive("criteria"))))
                    }
                }
            )

            add(
                buildJsonObject {
                    put("name", TOOL_GET_RECENT_FINDINGS)
                    put("description", "Fetch recent findings and unread alerts from the user's Scout inbox.")
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("limit") {
                                put("type", "INTEGER")
                                put("description", "Max number of findings to retrieve (default 5).")
                            }
                            putJsonObject("unread_only") {
                                put("type", "BOOLEAN")
                                put("description", "True to only fetch unread findings.")
                            }
                        }
                    }
                }
            )

            add(
                buildJsonObject {
                    put("name", TOOL_LIST_WATCHES)
                    put("description", "List the user's configured Scout watches (active, paused, or all).")
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("filter") {
                                put("type", "STRING")
                                put("description", "Filter: 'all', 'active', or 'paused'.")
                            }
                        }
                    }
                }
            )

            add(
                buildJsonObject {
                    put("name", TOOL_UPDATE_WATCH)
                    put("description", "Modify an existing watch's criteria, title, interval, confirmed-only, or one-shot mode.")
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("query_or_id") {
                                put("type", "STRING")
                                put("description", "Existing watch title keyword or numeric ID.")
                            }
                            putJsonObject("new_title") {
                                put("type", "STRING")
                                put("description", "Optional updated English title.")
                            }
                            putJsonObject("new_criteria") {
                                put("type", "STRING")
                                put("description", "Optional updated English criteria.")
                            }
                            putJsonObject("check_frequency_hours") {
                                put("type", "INTEGER")
                                put("description", "Optional updated check frequency in hours (1-168).")
                            }
                            putJsonObject("confirmed_only") {
                                put("type", "BOOLEAN")
                                put("description", "Optional updated confirmed-only toggle.")
                            }
                            putJsonObject("one_shot") {
                                put("type", "BOOLEAN")
                                put("description", "Optional updated one-shot toggle.")
                            }
                        }
                        put("required", JsonArray(listOf(JsonPrimitive("query_or_id"))))
                    }
                }
            )

            add(
                buildJsonObject {
                    put("name", TOOL_SET_WATCH_ACTIVE)
                    put("description", "Pause or resume a specific watch by name/ID, or pass 'all' to pause/resume all background checks.")
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("query_or_id") {
                                put("type", "STRING")
                                put("description", "Watch title keyword, numeric ID, or 'all'.")
                            }
                            putJsonObject("is_active") {
                                put("type", "BOOLEAN")
                                put("description", "False to pause, true to resume.")
                            }
                        }
                        put("required", JsonArray(listOf(JsonPrimitive("query_or_id"), JsonPrimitive("is_active"))))
                    }
                }
            )

            add(
                buildJsonObject {
                    put("name", TOOL_DELETE_WATCH)
                    put("description", "Permanently delete a watch when explicitly requested by the user.")
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("query_or_id") {
                                put("type", "STRING")
                                put("description", "Watch title keyword or numeric ID to delete.")
                            }
                        }
                        put("required", JsonArray(listOf(JsonPrimitive("query_or_id"))))
                    }
                }
            )

            add(
                buildJsonObject {
                    put("name", TOOL_TRIGGER_WATCH_CHECK)
                    put("description", "Trigger an immediate background check now for a specific watch or 'all' active watches.")
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("query_or_id") {
                                put("type", "STRING")
                                put("description", "Watch title keyword, numeric ID, or 'all'.")
                            }
                        }
                    }
                }
            )

            add(
                buildJsonObject {
                    put("name", TOOL_MARK_FINDINGS_READ)
                    put("description", "Mark all unread findings in the Scout inbox as read.")
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {}
                    }
                }
            )
        }
    }
}
