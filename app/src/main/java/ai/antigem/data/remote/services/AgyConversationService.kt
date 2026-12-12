package ai.antigem.data.remote.services

import android.util.Log
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyHubClient.SummariesUpdate

import ai.antigem.domain.model.Conversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

import exa.language_server_pb.CascadeConfig
import exa.language_server_pb.CascadePlannerConfig
import exa.language_server_pb.CascadeRunStatus
import exa.language_server_pb.ConversationAnnotations
import exa.language_server_pb.ClientTrajectoryVerbosity
import exa.language_server_pb.CortexStepType
import exa.language_server_pb.DeleteCascadeTrajectoryRequest
import exa.language_server_pb.ForkConversationRequest
import exa.language_server_pb.GetCascadeTrajectoryStepsRequest
import exa.language_server_pb.JetboxSubscribeToSummariesRequest
import exa.language_server_pb.Model
import exa.language_server_pb.ModelOrAlias
import exa.language_server_pb.RevertToCascadeStepRequest
import exa.language_server_pb.Step
import exa.language_server_pb.UpdateConversationAnnotationsRequest

/**
 * Dedicated RPC service for conversation lifecycle: summaries subscription, step counting,
 * conversation forking, deletion, trajectory loading, and message reverting.
 */
class AgyConversationService {
    companion object {
        private const val TAG = "AgyConversationService"
        val instance by lazy { AgyConversationService() }

        private val ISO_FORMAT = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    /**
     * Subscribes to live conversation summary updates pushed by the AGY daemon via typed Wire LanguageServerService.
     */
    fun subscribeToSummaries(hubUrl: String = AuthPreferences.currentHubUrl, cloud: Boolean = false): Flow<SummariesUpdate> = flow {
        if (!ai.antigem.data.remote.AgyBridgeService.instance.awaitHubReady(timeoutMs = 10_000L)) {
            throw Exception("Antigravity Hub is not running")
        }
        // cloud = the account's Antigravity cloud chats (Remote Agents), which the hub lists on request
        val request = if (cloud) JetboxSubscribeToSummariesRequest(backend = exa.language_server_pb.BackendType.BACKEND_TYPE_REMOTE_AICODE)
            else JetboxSubscribeToSummariesRequest()
        AgyLanguageService.JetboxSubscribeToSummaries().asFlowSafely(request)
            .collect { response ->
                try {
                    val frameList = mutableListOf<Conversation>()
                    val removedIds = response.deletes.toMutableSet()

                    for ((cid, summaryObj) in response.updates) {
                        // what the chat waits for and the step it is on, for notifications (idle chats: one map read)
                        if (!cloud) ai.antigem.data.attention.AttentionHub.onAgySummary(cid, summaryObj)
                        val annotations = summaryObj.annotations
                        if (annotations != null) lastAnnotations[cid] = annotations else lastAnnotations.remove(cid)
                        val annTitle = annotations?.title?.takeIf { it.isNotBlank() }
                        val rawSummary = summaryObj.summary.takeIf { it.isNotBlank() }
                        val stepCount = summaryObj.step_count
                        val status = summaryObj.status
                        val isDeleted = status == CascadeRunStatus.CASCADE_RUN_STATUS_UNSPECIFIED && summaryObj.killed

                        val hasContent = (annTitle != null || rawSummary != null || stepCount > 0) && !isDeleted
                        if (!hasContent) {
                            removedIds.add(cid)
                            continue
                        }

                        val summary = annTitle ?: rawSummary ?: "Conversation"
                        val createdTime = summaryObj.created_time?.let { ts ->
                            ts.seconds * 1000L + (ts.nanos / 1_000_000L)
                        }
                        val lastModEpoch = summaryObj.last_modified_time?.let { ts ->
                            ts.seconds * 1000L + (ts.nanos / 1_000_000L)
                        } ?: if (cloud || summaryObj.cloud) {
                            // a cloud chat without the time: its start time (0 if none; AgyChatBackend keeps the newest
                            // time it saw), never "now", which lifted it to the top of the list until the next frame
                            createdTime ?: 0L
                        } else System.currentTimeMillis()

                        val createdEpoch = createdTime ?: lastModEpoch

                        val notFullyIdle = summaryObj.not_fully_idle
                        val hasActivity = summaryObj.has_activity
                        val isRunning = status == CascadeRunStatus.CASCADE_RUN_STATUS_RUNNING

                        val metaObj = summaryObj.trajectory_metadata
                        val toolSource = metaObj?.source_metadata?.tool
                        val parentCid = metaObj?.parent_conversation_id?.takeIf { it.isNotBlank() && it != cid }
                            ?: toolSource?.conversation_id?.takeIf { it.isNotBlank() && it != cid }
                            ?: summaryObj.fork_parent_conversation_id.takeIf { it.isNotBlank() && it != cid }
                            ?: metaObj?.root_conversation_id?.takeIf { it.isNotBlank() && it != cid }
                        val subagentSpec = metaObj?.subagent_spec
                        val subagentRole = subagentSpec?.role?.takeIf { it.isNotBlank() }
                            ?: toolSource?.title?.takeIf { it.isNotBlank() }
                        val subagentTypeName = subagentSpec?.type_name?.takeIf { it.isNotBlank() }
                            ?: toolSource?.tool_call?.name?.takeIf { it.isNotBlank() }
                        val nestingDepth = metaObj?.nesting_depth?.takeIf { it > 0 }
                            ?: if (parentCid != null) 1 else 0

                        val wsUri = metaObj?.workspace_uris?.firstOrNull { it.isNotBlank() }
                            ?: summaryObj.workspaces.firstOrNull()?.workspace_folder_absolute_uri?.takeIf { it.isNotBlank() }
                            ?: ""

                        frameList.add(
                            Conversation(
                                id = cid,
                                // a summary made from the first prompt can carry the app's hidden blocks
                                title = ai.antigem.data.remote.PromptExpansion.cleanTitle(summary),
                                modelId = "",
                                sessionId = cid,
                                summary = summary,
                                createdAt = createdEpoch,
                                updatedAt = lastModEpoch,
                                isRunning = isRunning,
                                notFullyIdle = notFullyIdle,
                                hasActivity = hasActivity,
                                runStatus = status.name,
                                stepCount = stepCount,
                                workspaceUri = wsUri,
                                parentConversationId = parentCid,
                                subagentRole = subagentRole,
                                subagentTypeName = subagentTypeName,
                                nestingDepth = nestingDepth,
                                archived = annotations?.archived == true,
                                cloudProjectId = if (cloud || summaryObj.cloud) metaObj?.project_id.orEmpty() else null
                            )
                        )
                    }
                    if (!cloud) ai.antigem.data.attention.AttentionHub.onAgyRemoved(removedIds)
                    emit(SummariesUpdate(frameList, removedIds))
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing conversation updates: ${e.message}", e)
                }
            }
    }.flowOn(Dispatchers.IO)

    /**
     * Gets raw step count for a conversation
     */
    suspend fun getRawStepCount(cascadeId: String, hubUrl: String = AuthPreferences.currentHubUrl): Int =
        withContext(Dispatchers.IO) {
            val req = GetCascadeTrajectoryStepsRequest(
                cascade_id = cascadeId,
                trajectory_verbosity = ClientTrajectoryVerbosity.CLIENTTRAJECTORYVERBOSITY_CLIENT_TRAJECTORY_VERBOSITY_UNSPECIFIED
            )
            AgyLanguageService.GetCascadeTrajectorySteps().executeSafely(req).map { res ->
                res.steps.size
            }.getOrDefault(0)
        }

    /**
     * Forks conversation up to the specified stepIndex (or latest step if null)
     */
    suspend fun forkConversation(
        sourceCascadeId: String,
        forkAtStepIndex: Int? = null,
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<String> = withContext(Dispatchers.IO) {
        val rawCount = getRawStepCount(sourceCascadeId, hubUrl)
        val targetStep = when {
            forkAtStepIndex != null -> forkAtStepIndex.coerceIn(0, (rawCount - 1).coerceAtLeast(0))
            rawCount > 0 -> rawCount - 1
            else -> 0
        }

        val req = ForkConversationRequest(
            source_cascade_id = sourceCascadeId,
            fork_at_step_index = targetStep
        )
        AgyLanguageService.ForkConversation().executeSafely(req).map { res ->
            res.new_cascade_id
        }
    }

    data class ForkBeforeStepResult(
        val newCascadeId: String,
        val stepCountAfterFork: Int
    )

    private fun isUserInputStep(step: Step): Boolean =
        step.type == CortexStepType.CORTEX_STEP_TYPE_USER_INPUT || step.user_input != null

    private suspend fun fetchStepsWithRetry(
        cascadeId: String,
        hubUrl: String,
        attempts: Int = 5,
        delayMs: Long = 150L
    ): List<Step> {
        for (attempt in 0 until attempts) {
            val steps = getCascadeTrajectorySteps(cascadeId, hubUrl).getOrNull()
            if (!steps.isNullOrEmpty()) return steps
            if (attempt < attempts - 1) kotlinx.coroutines.delay(delayMs)
        }
        return emptyList()
    }

    private suspend fun fetchTrimmedSteps(
        cascadeId: String,
        maxUserTurns: Int,
        hubUrl: String
    ): List<Step> {
        var latest = emptyList<Step>()
        for (attempt in 0 until 5) {
            val steps = getCascadeTrajectorySteps(cascadeId, hubUrl).getOrNull()
            if (!steps.isNullOrEmpty()) {
                latest = steps
                val userCount = steps.count { isUserInputStep(it) }
                if (userCount <= maxUserTurns) return steps
            }
            if (attempt < 4) kotlinx.coroutines.delay(120L)
        }
        return latest
    }

    /**
     * Counts how many USER_INPUT steps appear strictly before [beforeStepIndex] in [cascadeId].
     * Used for paginated long chats (`loadedFrom > 0`) to compute exact 0-based user turn indices.
     */
    suspend fun countUserTurnsBeforeStep(
        cascadeId: String,
        beforeStepIndex: Int,
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Int = withContext(Dispatchers.IO) {
        if (beforeStepIndex <= 0) return@withContext 0
        val steps = getCascadeTrajectorySteps(cascadeId, hubUrl).getOrNull() ?: return@withContext 0
        val limit = beforeStepIndex.coerceAtMost(steps.size)
        var count = 0
        for (i in 0 until limit) {
            if (isUserInputStep(steps[i])) count++
        }
        count
    }

    /**
     * Forks [sourceCascadeId] into a brand-new cascade containing EXACTLY [targetTurnIndex] user turns
     * (turns `0 until targetTurnIndex`), leaving [sourceCascadeId] completely untouched.
     *
     * Two-tier strategy with step verification:
     * 1. Fast path: try forking at `targetUserStepIndex - 1` (the completed assistant step right before
     *    turn [targetTurnIndex], since the daemon rejects forking directly on a USER_INPUT step).
     *    Accept only if all turns `0 until targetTurnIndex` and all steps before [targetUserStepIndex] survived.
     * 2. Fallback: if the fast path fails or cuts too early, run a full fork (`forkAtStepIndex = null`,
     *    identical to official sidebar Fork) and trim ONLY the new copy via [revertUserMessage].
     */
    suspend fun forkConversationBeforeStep(
        sourceCascadeId: String,
        targetUserStepIndex: Int,
        targetTurnIndex: Int,
        modelEnum: String = "",
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<ForkBeforeStepResult> = withContext(Dispatchers.IO) {
        var candidateId: String? = null
        var steps: List<Step> = emptyList()
        var userIndices: List<Int> = emptyList()
        var directError: Throwable? = null

        // Tier 1: try direct fork on the completed step right before targetUserStepIndex.
        if (targetUserStepIndex > 0) {
            val preStep = (targetUserStepIndex - 1).coerceAtLeast(0)
            val directRes = forkConversation(
                sourceCascadeId = sourceCascadeId,
                forkAtStepIndex = preStep,
                hubUrl = hubUrl
            )
            if (directRes.isSuccess) {
                val id = directRes.getOrThrow()
                if (id.isNotBlank()) {
                    val fetched = fetchStepsWithRetry(id, hubUrl)
                    val fetchedUsers = fetched.indices.filter { isUserInputStep(fetched[it]) }
                    val keptCompletePrefix = fetchedUsers.size > targetTurnIndex ||
                        (fetchedUsers.size == targetTurnIndex && fetched.size >= targetUserStepIndex)
                    if (keptCompletePrefix) {
                        candidateId = id
                        steps = fetched
                        userIndices = fetchedUsers
                    } else {
                        Log.w(
                            TAG,
                            "Direct fork at step $preStep kept ${fetchedUsers.size} turns / ${fetched.size} steps " +
                                "(need $targetTurnIndex turns, >= $targetUserStepIndex steps); falling back to full fork"
                        )
                        deleteCascadeTrajectory(id, hubUrl)
                    }
                }
            } else {
                directError = directRes.exceptionOrNull()
                Log.w(TAG, "Direct fork at step $preStep failed (${directError?.message}); falling back to full fork")
            }
        }

        // Tier 2: fall back to a full fork (forkAtStepIndex = null, identical to official sidebar Fork).
        val finalId: String = if (candidateId != null) {
            candidateId
        } else {
            val fullRes = forkConversation(
                sourceCascadeId = sourceCascadeId,
                forkAtStepIndex = null,
                hubUrl = hubUrl
            )
            if (fullRes.isFailure) {
                return@withContext Result.failure(
                    fullRes.exceptionOrNull() ?: directError ?: Exception("Fork failed")
                )
            }
            val id = fullRes.getOrThrow()
            if (id.isBlank()) {
                return@withContext Result.failure(Exception("Fork returned empty conversation ID"))
            }
            steps = fetchStepsWithRetry(id, hubUrl)
            userIndices = steps.indices.filter { isUserInputStep(steps[it]) }
            if (userIndices.size < targetTurnIndex) {
                deleteCascadeTrajectory(id, hubUrl)
                return@withContext Result.failure(
                    Exception("Forked branch has ${userIndices.size} turns (expected >= $targetTurnIndex)")
                )
            }
            id
        }

        // Tier 3: trim any extra turns starting at targetTurnIndex on the NEW cascade ONLY.
        if (userIndices.size > targetTurnIndex) {
            val cutStep = userIndices[targetTurnIndex]
            val revRes = revertUserMessage(finalId, modelEnum, cutStep, hubUrl)
            if (revRes.isFailure) {
                deleteCascadeTrajectory(finalId, hubUrl)
                return@withContext Result.failure(
                    Exception("Trim forked branch failed at step $cutStep: ${revRes.exceptionOrNull()?.message ?: "unknown"}")
                )
            }
            steps = fetchTrimmedSteps(finalId, targetTurnIndex, hubUrl)
        }

        Result.success(ForkBeforeStepResult(newCascadeId = finalId, stepCountAfterFork = steps.size))
    }

    /**
     * Deletes a conversation trajectory from daemon storage
     */
    suspend fun deleteCascadeTrajectory(
        cascadeId: String,
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val req = DeleteCascadeTrajectoryRequest(cascade_id = cascadeId)
        AgyLanguageService.DeleteCascadeTrajectory().executeSafely(req).map { true }
    }

    /**
     * Sets a custom conversation title. Stored by the daemon in ConversationAnnotations.title; the summaries stream
     * pushes it back. merge_annotations keeps the other annotations (pinned, archived, tags, ...).
     */
    suspend fun updateConversationTitle(
        cascadeId: String,
        title: String,
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val req = UpdateConversationAnnotationsRequest(
            cascade_ids = listOf(cascadeId),
            annotations = ConversationAnnotations(title = title),
            merge_annotations = true
        )
        AgyLanguageService.UpdateConversationAnnotations().executeSafely(req).map { }
    }

    /** The annotations the summaries stream last pushed per chat (archive toggling sends them back whole). */
    private val lastAnnotations = java.util.concurrent.ConcurrentHashMap<String, ConversationAnnotations>()

    /**
     * Archives or unarchives a chat (ConversationAnnotations.archived, as the Antigravity IDE does). The known
     * annotations are sent back whole without merging: a merge may skip `archived = false`, the proto default.
     */
    suspend fun setConversationArchived(
        cascadeId: String,
        archived: Boolean,
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val stamp = exa.language_server_pb.Timestamp(seconds = now / 1000, nanos = ((now % 1000) * 1_000_000).toInt())
        val known = lastAnnotations[cascadeId]
        val req = UpdateConversationAnnotationsRequest(
            cascade_ids = listOf(cascadeId),
            annotations = (known ?: ConversationAnnotations()).copy(archived = archived, archival_status_timestamp = stamp),
            merge_annotations = known == null
        )
        AgyLanguageService.UpdateConversationAnnotations().executeSafely(req).map { }
    }

    /**
     * The full copy of the step at [stepIndex] (the live stream's PROD_UI verbosity leaves out diffs, file contents and
     * pictures), read when its card is opened. The candidates, best first: the list's first step (the hub starts it at
     * the offset) and the step at [stepIndex] (a hub that ignored the offset sends every step); the caller keeps the one
     * that matches the step it has. Empty when it can't be read. Only these two are kept: the rest of the reply is
     * dropped here, on the IO thread.
     */
    suspend fun getFullStepCandidates(cascadeId: String, stepIndex: Int): List<exa.language_server_pb.Step> =
        withContext(Dispatchers.IO) {
            // the bridge runs next to the hub: it reads the steps there and sends only these (one step to download
            // instead of the rest of the chat). An older bridge, or none: read from the hub as below.
            bridgeStepCandidates(cascadeId, stepIndex)?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
            val req = GetCascadeTrajectoryStepsRequest(
                cascade_id = cascadeId,
                step_offset = stepIndex,
                trajectory_verbosity = ClientTrajectoryVerbosity.CLIENTTRAJECTORYVERBOSITY_CLIENT_TRAJECTORY_VERBOSITY_UNSPECIFIED
            )
            val steps = AgyLanguageService.GetCascadeTrajectorySteps().executeSafely(req).getOrNull()?.steps
                ?: return@withContext emptyList()
            listOfNotNull(steps.firstOrNull(), steps.getOrNull(stepIndex)?.takeIf { stepIndex > 0 })
        }

    /**
     * The same candidates from the bridge's `/api/agy/step` (a GetCascadeTrajectoryStepsResponse holding only them).
     * Null when the bridge can't answer (not running, an older bridge without it, another hub): the caller reads the
     * hub itself then.
     */
    private fun bridgeStepCandidates(cascadeId: String, stepIndex: Int): List<exa.language_server_pb.Step>? = runCatching {
        val base = AuthPreferences.currentBridgeHttpUrl.trimEnd('/').takeIf { it.isNotBlank() } ?: return null
        val url = "$base/api/agy/step?cascade=${java.net.URLEncoder.encode(cascadeId, "UTF-8")}&index=$stepIndex"
        val request = okhttp3.Request.Builder().url(url).get().build()
        ai.antigem.data.remote.AgyBridgeService.instance.client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bytes = resp.body?.bytes() ?: return null
            exa.language_server_pb.GetCascadeTrajectoryStepsResponse.ADAPTER.decode(bytes).steps
        }
    }.getOrNull()

    /**
     * The full checkpoint (compaction) at [stepIndex]. The live stream sends a checkpoint step without its summary and
     * counts, so its row reads them here. Null when it can't be read.
     */
    suspend fun getCheckpoint(cascadeId: String, stepIndex: Int): exa.language_server_pb.CortexStepCheckpoint? =
        withContext(Dispatchers.IO) {
            val req = GetCascadeTrajectoryStepsRequest(
                cascade_id = cascadeId,
                step_offset = stepIndex,
                trajectory_verbosity = ClientTrajectoryVerbosity.CLIENTTRAJECTORYVERBOSITY_CLIENT_TRAJECTORY_VERBOSITY_UNSPECIFIED
            )
            val steps = AgyLanguageService.GetCascadeTrajectorySteps().executeSafely(req).getOrNull()?.steps ?: return@withContext null
            // the list starts at the step (a hub that ignored the offset would send every step)
            steps.firstOrNull()?.checkpoint ?: steps.getOrNull(stepIndex)?.checkpoint
        }

    /**
     * Loads raw trajectory steps for a conversation via Wire typed RPC
     */
    suspend fun getCascadeTrajectorySteps(
        cascadeId: String,
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<List<Step>> = withContext(Dispatchers.IO) {
        val req = GetCascadeTrajectoryStepsRequest(
            cascade_id = cascadeId,
            trajectory_verbosity = ClientTrajectoryVerbosity.CLIENTTRAJECTORYVERBOSITY_CLIENT_TRAJECTORY_VERBOSITY_UNSPECIFIED
        )
        AgyLanguageService.GetCascadeTrajectorySteps().executeSafely(req).map { res ->
            res.steps
        }
    }

    private fun toModelProto(name: String?): Model? {
        if (name.isNullOrBlank()) return null
        return try {
            Model.valueOf(name)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reverts a user message turn on the AGY hub daemon trajectory.
     * If [targetStepIndex] is provided, reverts to the step before that user message.
     * If [targetStepIndex] is null, reverts to the step before the last user message.
     */
    suspend fun revertUserMessage(
        cascadeId: String,
        modelEnum: String = "",
        targetStepIndex: Int? = null,
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<Int> = withContext(Dispatchers.IO) {
        val resolvedModelStr = ai.antigem.data.remote.AgyHubClient.resolveModelEnum(modelEnum)
        val modelProto = toModelProto(resolvedModelStr)

        val targetStep = if (targetStepIndex != null) {
            if (targetStepIndex <= 0) {
                deleteCascadeTrajectory(cascadeId, hubUrl)
                return@withContext Result.success(-1)
            }
            (targetStepIndex - 1).coerceAtLeast(0)
        } else {
            val stepsRes = getCascadeTrajectorySteps(cascadeId, hubUrl)
            if (!stepsRes.isSuccess) {
                return@withContext Result.failure(
                    stepsRes.exceptionOrNull() ?: Exception("Failed to get trajectory steps")
                )
            }
            val steps = stepsRes.getOrThrow()
            var lastUserIdx = -1
            for (i in (steps.size - 1) downTo 0) {
                val step = steps[i]
                if (step.type == CortexStepType.CORTEX_STEP_TYPE_USER_INPUT || step.user_input != null) {
                    lastUserIdx = i
                    break
                }
            }

            if (lastUserIdx <= 0) {
                deleteCascadeTrajectory(cascadeId, hubUrl)
                return@withContext Result.success(-1)
            }
            (lastUserIdx - 1).coerceAtLeast(0)
        }

        val req = RevertToCascadeStepRequest(
            cascade_id = cascadeId,
            step_index = targetStep,
            conversation_only = true,
            override_config = CascadeConfig(
                planner_config = CascadePlannerConfig(
                    requested_model = if (modelProto != null) ModelOrAlias(model = modelProto) else null
                )
            )
        )
        AgyLanguageService.RevertToCascadeStep().executeSafely(req).map { targetStep }
    }

    suspend fun revertLastUserMessage(
        cascadeId: String,
        modelEnum: String = "",
        hubUrl: String = AuthPreferences.currentHubUrl
    ): Result<Int> = revertUserMessage(cascadeId, modelEnum, null, hubUrl)
}

