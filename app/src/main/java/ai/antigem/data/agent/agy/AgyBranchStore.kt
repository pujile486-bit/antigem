package ai.antigem.data.agent.agy

import android.content.Context
import android.util.Log
import ai.antigem.domain.model.Conversation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * One branch (Antigravity cascade) inside an in-conversation branch tree.
 *
 * Uses 0-based USER turn index ([forkTurnIndex]) instead of raw daemon stepIndex,
 * so internal tool/checkpoint steps can never cause branch switchers to drift or misalign.
 *
 * Tree invariant:
 * - Root node has [parentCascadeId] == null and [forkTurnIndex] == -1.
 * - Every non-root child strictly satisfies: child.forkTurnIndex > parent.forkTurnIndex.
 */
@Serializable
data class BranchNode(
    val cascadeId: String,
    val parentCascadeId: String? = null,
    /** 0-based user turn index where this branch diverged from [parentCascadeId] (-1 for root). */
    val forkTurnIndex: Int = -1,
    /** Short human-readable preview of the user message that created/characterizes this branch. */
    val promptPreview: String = "",
    /** Observed user turn previews (0-based userTurnIndex -> preview text) for this cascade. */
    val turnPreviews: Map<Int, String> = emptyMap(),
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
data class BranchTree(
    val treeId: String,
    val rootCascadeId: String,
    val activeLeafId: String,
    val nodes: List<BranchNode>,
    /** Key: "$ownerCascadeId:$forkTurnIndex:$optionRootId" -> last visited leaf cascadeId under that option. */
    val lastLeafBySlot: Map<String, String> = emptyMap()
)

@Serializable
private data class BranchStoreDiskData(
    val version: Int = CURRENT_SCHEMA_VERSION,
    val trees: List<BranchTree> = emptyList()
)

private const val CURRENT_SCHEMA_VERSION = 2

/**
 * Switcher state for a single forked user turn on the currently displayed conversation.
 */
data class BranchSlotInfo(
    val ownerCascadeId: String,
    /** 0-based user turn index in the conversation where this switcher attaches. */
    val turnIndex: Int,
    /** 0-based index of the currently active option. */
    val currentIndex: Int,
    /** Total number of options at this fork point (>= 2). */
    val totalCount: Int,
    val prevTargetCascadeId: String?,
    val nextTargetCascadeId: String?
)

/**
 * One visual row inside the full Branch Tree bottom sheet (pre-order DFS).
 */
data class BranchTreeRow(
    val cascadeId: String,
    val depth: Int,
    val forkTurnIndex: Int,
    val previewText: String,
    val isActive: Boolean,
    val isOnActivePath: Boolean,
    val createdAt: Long,
    val canDelete: Boolean
)

data class BranchTreeOverview(
    val treeId: String,
    val activeCascadeId: String,
    val rows: List<BranchTreeRow>
)

/**
 * Immutable snapshot of all persisted branch trees, safe to read from any thread or Compose flow.
 */
class BranchStoreSnapshot(val trees: List<BranchTree>) {
    val treeByCascadeId: Map<String, BranchTree> = buildMap {
        for (tree in trees) {
            for (node in tree.nodes) {
                put(node.cascadeId, tree)
            }
        }
    }

    val nodeByCascadeId: Map<String, BranchNode> = buildMap {
        for (tree in trees) {
            for (node in tree.nodes) {
                put(node.cascadeId, node)
            }
        }
    }

    fun treeOf(cascadeId: String?): BranchTree? = cascadeId?.let { treeByCascadeId[it] }

    fun allCascadeIdsInTree(cascadeId: String): Set<String> {
        val tree = treeByCascadeId[cascadeId] ?: return setOf(cascadeId)
        return tree.nodes.mapTo(LinkedHashSet()) { it.cascadeId }
    }

    fun isSameTreeParent(cascadeId: String, parentCascadeId: String?): Boolean {
        if (parentCascadeId.isNullOrBlank()) return false
        val t1 = treeByCascadeId[cascadeId] ?: return false
        val t2 = treeByCascadeId[parentCascadeId] ?: return false
        return t1.treeId == t2.treeId
    }

    /**
     * Cascade IDs belonging to branch trees that should be hidden in the sidebar so each
     * tree collapses into a single representative entry.
     */
    fun hiddenBranchIds(liveIds: Set<String>, openCascadeId: String?): Set<String> {
        if (trees.isEmpty()) return emptySet()
        val hidden = HashSet<String>()
        for (tree in trees) {
            if (tree.nodes.size <= 1) continue
            val repId = when {
                openCascadeId != null && tree.nodes.any { it.cascadeId == openCascadeId } -> openCascadeId
                tree.activeLeafId in liveIds -> tree.activeLeafId
                else -> tree.nodes
                    .filter { it.cascadeId in liveIds }
                    .maxByOrNull { it.createdAt }
                    ?.cascadeId
            } ?: continue
            for (node in tree.nodes) {
                if (node.cascadeId != repId) hidden.add(node.cascadeId)
            }
        }
        return hidden
    }

    /**
     * Normalizes a sidebar conversation row that represents a branch tree:
     * clears intra-tree [Conversation.parentConversationId] (so forked branches aren't rendered as subagents),
     * keeps root's stable title when appropriate, and aggregates latest updatedAt / running indicator.
     */
    fun normalizeSidebarRow(conv: Conversation, allById: Map<String, Conversation>): Conversation {
        val tree = treeByCascadeId[conv.id] ?: return conv
        val clearParent = isSameTreeParent(conv.id, conv.parentConversationId)
        var maxUpdated = conv.updatedAt
        var anyRunning = conv.isRunning
        for (node in tree.nodes) {
            val other = allById[node.cascadeId] ?: continue
            if (other.updatedAt > maxUpdated) maxUpdated = other.updatedAt
            if (other.isRunning) anyRunning = true
        }
        if (!clearParent && maxUpdated == conv.updatedAt && anyRunning == conv.isRunning) return conv
        return conv.copy(
            parentConversationId = if (clearParent) null else conv.parentConversationId,
            nestingDepth = if (clearParent) 0 else conv.nestingDepth,
            updatedAt = maxUpdated,
            isRunning = anyRunning
        )
    }

    /**
     * Computes every `< current / total >` branch switcher visible on [cascadeId]'s timeline,
     * keyed cleanly by 0-based user turn index.
     */
    fun slotsForConversation(cascadeId: String): List<BranchSlotInfo> {
        val tree = treeByCascadeId[cascadeId] ?: return emptyList()
        if (tree.nodes.size <= 1) return emptyList()
        val byId = tree.nodes.associateBy { it.cascadeId }
        val path = ancestorPath(byId, cascadeId)
        if (path.isEmpty()) return emptyList()

        val childrenByParent = tree.nodes
            .filter { it.parentCascadeId != null }
            .groupBy { it.parentCascadeId!! }

        val result = ArrayList<BranchSlotInfo>()
        for (i in path.indices) {
            val owner = path[i]
            val nextChild = if (i + 1 < path.size) path[i + 1] else null
            val directChildren = childrenByParent[owner.cascadeId].orEmpty()
            if (directChildren.isEmpty()) continue

            val grouped = directChildren.groupBy { it.forkTurnIndex }
            val sortedTurns = grouped.keys.sorted()

            for (turnIdx in sortedTurns) {
                if (turnIdx < 0) continue
                val isCase1: Boolean
                if (nextChild != null) {
                    if (turnIdx > nextChild.forkTurnIndex) {
                        // Diverged on owner AFTER our path already left owner at nextChild.forkTurnIndex.
                        continue
                    }
                    isCase1 = (turnIdx == nextChild.forkTurnIndex)
                } else {
                    isCase1 = false
                }

                val groupChildren = grouped[turnIdx].orEmpty()
                    .sortedWith(compareBy<BranchNode> { it.createdAt }.thenBy { it.cascadeId })
                if (groupChildren.isEmpty()) continue

                val options = ArrayList<BranchNode>(groupChildren.size + 1)
                options.add(owner)
                options.addAll(groupChildren)

                val activeOption = if (isCase1) nextChild!! else owner
                val currentIndex = options.indexOfFirst { it.cascadeId == activeOption.cascadeId }.coerceAtLeast(0)
                val slotPrefix = "${owner.cascadeId}:$turnIdx:"

                fun resolveLeaf(opt: BranchNode): String {
                    val remembered = tree.lastLeafBySlot[slotPrefix + opt.cascadeId]
                    return if (remembered != null && byId.containsKey(remembered)) remembered else opt.cascadeId
                }

                val prevTarget = if (currentIndex > 0) resolveLeaf(options[currentIndex - 1]) else null
                val nextTarget = if (currentIndex + 1 < options.size) resolveLeaf(options[currentIndex + 1]) else null

                result.add(
                    BranchSlotInfo(
                        ownerCascadeId = owner.cascadeId,
                        turnIndex = turnIdx,
                        currentIndex = currentIndex,
                        totalCount = options.size,
                        prevTargetCascadeId = prevTarget,
                        nextTargetCascadeId = nextTarget
                    )
                )
            }
        }
        return result
    }

    /**
     * Builds the full visual pre-order DFS tree for the Branch Tree Sheet, so the user can
     * see every branch at a glance and jump to any branch with a single tap.
     */
    fun treeOverviewFor(cascadeId: String): BranchTreeOverview? {
        val tree = treeByCascadeId[cascadeId] ?: return null
        if (tree.nodes.size <= 1) return null
        val byId = tree.nodes.associateBy { it.cascadeId }
        val root = byId[tree.rootCascadeId]
            ?: tree.nodes.firstOrNull { it.parentCascadeId == null }
            ?: return null

        val activePathIds = ancestorPath(byId, cascadeId).mapTo(HashSet()) { it.cascadeId }
        val childrenByParent = tree.nodes
            .filter { it.parentCascadeId != null }
            .groupBy { it.parentCascadeId!! }

        val rows = ArrayList<BranchTreeRow>(tree.nodes.size)
        val visited = HashSet<String>()

        fun dfs(node: BranchNode, depth: Int) {
            if (!visited.add(node.cascadeId)) return
            val preview = if (node.forkTurnIndex < 0) {
                node.turnPreviews[0]?.takeIf { it.isNotBlank() } ?: node.promptPreview
            } else {
                node.turnPreviews[node.forkTurnIndex]?.takeIf { it.isNotBlank() } ?: node.promptPreview
            }
            rows.add(
                BranchTreeRow(
                    cascadeId = node.cascadeId,
                    depth = depth,
                    forkTurnIndex = node.forkTurnIndex,
                    previewText = preview,
                    isActive = node.cascadeId == cascadeId,
                    isOnActivePath = node.cascadeId in activePathIds,
                    createdAt = node.createdAt,
                    canDelete = tree.nodes.size > 1
                )
            )
            val kids = childrenByParent[node.cascadeId].orEmpty()
                .sortedWith(compareBy<BranchNode> { it.forkTurnIndex }.thenBy { it.createdAt }.thenBy { it.cascadeId })
            for (kid in kids) {
                dfs(kid, depth + 1)
            }
        }

        dfs(root, 0)
        return BranchTreeOverview(
            treeId = tree.treeId,
            activeCascadeId = cascadeId,
            rows = rows
        )
    }

    companion object {
        internal fun ancestorPath(byId: Map<String, BranchNode>, leafCascadeId: String): List<BranchNode> {
            val reversed = ArrayList<BranchNode>()
            val visited = HashSet<String>()
            var cur = byId[leafCascadeId]
            while (cur != null && visited.add(cur.cascadeId)) {
                reversed.add(cur)
                cur = cur.parentCascadeId?.let { byId[it] }
            }
            reversed.reverse()
            return reversed
        }
    }
}

/**
 * Persistent store for Antigravity in-conversation branch trees (`filesDir/agy_branch_trees.json`).
 */
class AgyBranchStore(context: Context) {
    private val file = File(context.filesDir, "agy_branch_trees.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lock = Any()

    private val trees = ArrayList<BranchTree>()
    private val _snapshot = MutableStateFlow(BranchStoreSnapshot(emptyList()))
    val snapshot: StateFlow<BranchStoreSnapshot> = _snapshot.asStateFlow()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        val loaded = runCatching {
            if (!file.isFile) return@runCatching emptyList<BranchTree>()
            val text = file.readText()
            if (text.isBlank()) return@runCatching emptyList<BranchTree>()
            val disk = json.decodeFromString(BranchStoreDiskData.serializer(), text)
            // Schema v1 used raw stepIndex which drifted; start clean on v2.
            if (disk.version != CURRENT_SCHEMA_VERSION) {
                Log.i(TAG, "Ignoring incompatible branch tree schema v${disk.version}; starting clean v$CURRENT_SCHEMA_VERSION")
                return@runCatching emptyList<BranchTree>()
            }
            disk.trees.filter { it.nodes.size > 1 }
        }.onFailure { e ->
            Log.w(TAG, "Failed to load branch trees: ${e.message}")
        }.getOrDefault(emptyList())

        synchronized(lock) {
            trees.clear()
            trees.addAll(loaded)
            publishLocked(persist = false)
        }
    }

    private fun publishLocked(persist: Boolean) {
        val copy = trees.toList()
        _snapshot.value = BranchStoreSnapshot(copy)
        if (!persist) return
        val payload = BranchStoreDiskData(version = CURRENT_SCHEMA_VERSION, trees = copy)
        ioScope.launch {
            runCatching {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(json.encodeToString(BranchStoreDiskData.serializer(), payload))
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }.onFailure { e ->
                Log.w(TAG, "Failed to save branch trees: ${e.message}")
            }
        }
    }

    /**
     * Records a new branch [newCascadeId] created by editing or regenerating user turn [forkTurnIndex]
     * inside [sourceCascadeId], and marks [newCascadeId] as the active leaf.
     */
    fun recordBranch(
        sourceCascadeId: String,
        newCascadeId: String,
        forkTurnIndex: Int,
        newPromptPreview: String,
        sourceTurnPreviews: Map<Int, String> = emptyMap()
    ) {
        if (sourceCascadeId.isBlank() || newCascadeId.isBlank() || sourceCascadeId == newCascadeId) return
        val safeTurn = forkTurnIndex.coerceAtLeast(0)
        val cleanNewPreview = cleanPreview(newPromptPreview)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val existingIdx = trees.indexOfFirst { t -> t.nodes.any { it.cascadeId == sourceCascadeId } }
            val baseTree = if (existingIdx >= 0) {
                // Also refresh observed previews on sourceNode while we have them
                val existing = trees[existingIdx]
                if (sourceTurnPreviews.isEmpty()) existing else existing.copy(
                    nodes = existing.nodes.map { n ->
                        if (n.cascadeId == sourceCascadeId) {
                            val merged = n.turnPreviews + sourceTurnPreviews.mapValues { cleanPreview(it.value) }
                            val p = n.promptPreview.ifBlank {
                                if (n.forkTurnIndex < 0) merged[0].orEmpty() else merged[n.forkTurnIndex].orEmpty()
                            }
                            n.copy(promptPreview = p, turnPreviews = merged)
                        } else n
                    }
                )
            } else {
                val cleanMap = sourceTurnPreviews.mapValues { cleanPreview(it.value) }
                BranchTree(
                    treeId = UUID.randomUUID().toString(),
                    rootCascadeId = sourceCascadeId,
                    activeLeafId = sourceCascadeId,
                    nodes = listOf(
                        BranchNode(
                            cascadeId = sourceCascadeId,
                            parentCascadeId = null,
                            forkTurnIndex = -1,
                            promptPreview = cleanMap[0].orEmpty(),
                            turnPreviews = cleanMap,
                            createdAt = now - 1L
                        )
                    )
                )
            }

            // If newCascadeId already exists in this tree, just activate it.
            if (baseTree.nodes.any { it.cascadeId == newCascadeId }) {
                val updated = withActiveLeaf(baseTree, newCascadeId)
                if (existingIdx >= 0) trees[existingIdx] = updated else trees.add(updated)
                publishLocked(persist = true)
                return
            }

            val byId = baseTree.nodes.associateBy { it.cascadeId }
            val sourceNode = byId[sourceCascadeId] ?: return

            // Walk up while owner diverged at or after safeTurn -> strictly-increasing invariant guaranteed!
            var owner = sourceNode
            val visited = HashSet<String>()
            while (owner.parentCascadeId != null && owner.forkTurnIndex >= safeTurn && visited.add(owner.cascadeId)) {
                owner = byId[owner.parentCascadeId] ?: break
            }

            // Build initial turnPreviews for the new branch: shared prefix (< safeTurn) + new turn preview
            val prefixPreviews = sourceTurnPreviews
                .filterKeys { it < safeTurn }
                .mapValues { cleanPreview(it.value) } + (safeTurn to cleanNewPreview)

            val newNode = BranchNode(
                cascadeId = newCascadeId,
                parentCascadeId = owner.cascadeId,
                forkTurnIndex = safeTurn,
                promptPreview = cleanNewPreview,
                turnPreviews = prefixPreviews,
                createdAt = now
            )

            // First remember sourceCascadeId's deep position on the extended tree,
            // then switch activeLeafId to newCascadeId and remember its path too.
            val extended = baseTree.copy(nodes = baseTree.nodes + newNode)
            val rememberedSource = rememberPathSlots(extended, sourceCascadeId)
            val finalTree = withActiveLeaf(rememberedSource, newCascadeId)

            if (existingIdx >= 0) {
                trees[existingIdx] = finalTree
            } else {
                trees.add(finalTree)
            }
            publishLocked(persist = true)
        }
    }

    /**
     * Marks [cascadeId] as the active leaf of its branch tree (if it belongs to one).
     */
    fun setActiveBranch(cascadeId: String) {
        if (cascadeId.isBlank()) return
        synchronized(lock) {
            val idx = trees.indexOfFirst { t -> t.nodes.any { it.cascadeId == cascadeId } }
            if (idx < 0) return
            val updated = withActiveLeaf(trees[idx], cascadeId)
            if (updated == trees[idx]) return
            trees[idx] = updated
            publishLocked(persist = true)
        }
    }

    /**
     * Caches human-readable user turn previews for [cascadeId] so the Branch Tree Sheet always shows
     * accurate labels even for branches that aren't currently open.
     */
    fun syncTurnPreviews(cascadeId: String, previewsByTurn: Map<Int, String>) {
        if (cascadeId.isBlank() || previewsByTurn.isEmpty()) return
        synchronized(lock) {
            val idx = trees.indexOfFirst { t -> t.nodes.any { it.cascadeId == cascadeId } }
            if (idx < 0) return
            val tree = trees[idx]
            val nodeIdx = tree.nodes.indexOfFirst { it.cascadeId == cascadeId }
            if (nodeIdx < 0) return
            val node = tree.nodes[nodeIdx]
            var changed = false
            val merged = node.turnPreviews.toMutableMap()
            for ((turn, raw) in previewsByTurn) {
                val cleaned = cleanPreview(raw)
                if (cleaned.isNotBlank() && merged[turn] != cleaned) {
                    merged[turn] = cleaned
                    changed = true
                }
            }
            val desiredPrompt = if (node.forkTurnIndex < 0) {
                merged[0]?.takeIf { it.isNotBlank() } ?: node.promptPreview
            } else {
                merged[node.forkTurnIndex]?.takeIf { it.isNotBlank() } ?: node.promptPreview
            }
            if (!changed && desiredPrompt == node.promptPreview) return
            val newNodes = tree.nodes.toMutableList()
            newNodes[nodeIdx] = node.copy(promptPreview = desiredPrompt, turnPreviews = merged)
            trees[idx] = tree.copy(nodes = newNodes)
            publishLocked(persist = true)
        }
    }

    /**
     * Removes a single branch [targetCascadeId] from its tree while preserving all remaining branches
     * and the strictly-increasing [BranchNode.forkTurnIndex] invariant.
     *
     * Returns the replacement active cascade ID if the tree still has surviving branches (or null if
     * [targetCascadeId] was not in a tree / was the last node).
     */
    fun removeSingleBranch(targetCascadeId: String): String? {
        synchronized(lock) {
            val idx = trees.indexOfFirst { t -> t.nodes.any { it.cascadeId == targetCascadeId } }
            if (idx < 0) return null
            val tree = trees[idx]
            val target = tree.nodes.firstOrNull { it.cascadeId == targetCascadeId } ?: return null
            if (tree.nodes.size <= 1) {
                trees.removeAt(idx)
                publishLocked(persist = true)
                return null
            }

            val directChildren = tree.nodes.filter { it.parentCascadeId == targetCascadeId }
            val remaining = tree.nodes.filter { it.cascadeId != targetCascadeId }.toMutableList()
            var newRootId = tree.rootCascadeId
            var fallbackActive: String? = target.parentCascadeId

            if (target.parentCascadeId == null) {
                // Deleting root: promote the child sharing the longest prefix (max forkTurnIndex, earliest createdAt).
                val promoted = directChildren.maxWithOrNull(
                    compareBy<BranchNode> { it.forkTurnIndex }.thenByDescending { it.createdAt }
                )
                if (promoted != null) {
                    newRootId = promoted.cascadeId
                    fallbackActive = promoted.cascadeId
                    for (i in remaining.indices) {
                        val n = remaining[i]
                        if (n.cascadeId == promoted.cascadeId) {
                            remaining[i] = n.copy(
                                parentCascadeId = null,
                                forkTurnIndex = -1,
                                promptPreview = n.turnPreviews[0]?.takeIf { it.isNotBlank() } ?: n.promptPreview
                            )
                        } else if (n.parentCascadeId == targetCascadeId) {
                            remaining[i] = n.copy(parentCascadeId = promoted.cascadeId)
                        }
                    }
                }
            } else if (directChildren.isNotEmpty()) {
                // Deleting a non-root parent: promote its longest-prefix child into target's slot.
                val promoted = directChildren.maxWithOrNull(
                    compareBy<BranchNode> { it.forkTurnIndex }.thenByDescending { it.createdAt }
                )
                if (promoted != null) {
                    fallbackActive = promoted.cascadeId
                    for (i in remaining.indices) {
                        val n = remaining[i]
                        if (n.cascadeId == promoted.cascadeId) {
                            remaining[i] = n.copy(
                                parentCascadeId = target.parentCascadeId,
                                forkTurnIndex = target.forkTurnIndex,
                                promptPreview = n.turnPreviews[target.forkTurnIndex]?.takeIf { it.isNotBlank() } ?: n.promptPreview
                            )
                        } else if (n.parentCascadeId == targetCascadeId) {
                            remaining[i] = n.copy(parentCascadeId = promoted.cascadeId)
                        }
                    }
                }
            }

            val nextActive = if (tree.activeLeafId == targetCascadeId) {
                fallbackActive?.takeIf { id -> remaining.any { it.cascadeId == id } }
                    ?: remaining.firstOrNull { it.cascadeId == newRootId }?.cascadeId
                    ?: remaining.firstOrNull()?.cascadeId
            } else {
                tree.activeLeafId
            }

            // If only 1 branch remains, it's a normal single conversation again — drop the tree wrapper.
            if (remaining.size <= 1) {
                trees.removeAt(idx)
                publishLocked(persist = true)
                return remaining.firstOrNull()?.cascadeId
            }

            val validIds = remaining.mapTo(HashSet()) { it.cascadeId }
            val cleanedSlots = tree.lastLeafBySlot.filterValues { it in validIds }
            val updated = withActiveLeaf(
                tree.copy(
                    rootCascadeId = newRootId,
                    activeLeafId = nextActive ?: newRootId,
                    nodes = remaining,
                    lastLeafBySlot = cleanedSlots
                ),
                nextActive ?: newRootId
            )
            trees[idx] = updated
            publishLocked(persist = true)
            return updated.activeLeafId
        }
    }

    /**
     * Removes the entire branch tree containing [cascadeId] and returns all cascade IDs that belonged to it.
     */
    fun removeTreeFor(cascadeId: String): Set<String> {
        synchronized(lock) {
            val idx = trees.indexOfFirst { t -> t.nodes.any { it.cascadeId == cascadeId } }
            if (idx < 0) return setOf(cascadeId)
            val removed = trees.removeAt(idx)
            publishLocked(persist = true)
            return removed.nodes.mapTo(LinkedHashSet()) { it.cascadeId }
        }
    }

    private fun withActiveLeaf(tree: BranchTree, leafId: String): BranchTree {
        val remembered = rememberPathSlots(tree, leafId)
        return remembered.copy(activeLeafId = leafId)
    }

    private fun rememberPathSlots(tree: BranchTree, leafId: String): BranchTree {
        val byId = tree.nodes.associateBy { it.cascadeId }
        val path = BranchStoreSnapshot.ancestorPath(byId, leafId)
        if (path.isEmpty()) return tree

        val childrenByParent = tree.nodes
            .filter { it.parentCascadeId != null }
            .groupBy { it.parentCascadeId!! }

        val updatedMap = tree.lastLeafBySlot.toMutableMap()
        var changed = false

        for (i in path.indices) {
            val owner = path[i]
            val nextChild = if (i + 1 < path.size) path[i + 1] else null
            val directChildren = childrenByParent[owner.cascadeId].orEmpty()
            if (directChildren.isEmpty()) continue

            val grouped = directChildren.groupBy { it.forkTurnIndex }
            for (turnIdx in grouped.keys) {
                if (turnIdx < 0) continue
                val activeOptId = if (nextChild != null) {
                    if (turnIdx > nextChild.forkTurnIndex) continue
                    if (turnIdx == nextChild.forkTurnIndex) nextChild.cascadeId else owner.cascadeId
                } else {
                    owner.cascadeId
                }
                val key = "${owner.cascadeId}:$turnIdx:$activeOptId"
                if (updatedMap[key] != leafId) {
                    updatedMap[key] = leafId
                    changed = true
                }
            }
        }
        return if (changed) tree.copy(lastLeafBySlot = updatedMap) else tree
    }

    companion object {
        private const val TAG = "AgyBranchStore"

        internal fun cleanPreview(text: String): String =
            text.replace(Regex("\\s+"), " ").trim().take(80)
    }
}
