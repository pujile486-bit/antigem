package ai.antigem.data.agent.agy

import android.content.Context
import android.util.Log
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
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
 * A tree starts with a root node ([parentCascadeId] == null, [forkStepIndex] == -1).
 * Every edit or regenerate creates a child branch under the canonical owner of the
 * shared prefix before the edited turn.
 */
@Serializable
data class BranchNode(
    val cascadeId: String,
    val parentCascadeId: String? = null,
    /** Step index in [parentCascadeId]'s timeline where this branch diverged (-1 for root). */
    val forkStepIndex: Int = -1,
    /** Step index in THIS cascade of the replacement user message starting this branch (-1 for root). */
    val ownStartStepIndex: Int = -1,
    /** True when this branch diverged at the very first user turn of the conversation. */
    val isFirstUserTurn: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
data class BranchTree(
    val treeId: String,
    val rootCascadeId: String,
    val activeLeafId: String,
    val nodes: List<BranchNode>,
    /** Key: "$ownerCascadeId:$groupKey:$optionRootId" -> last visited leaf cascadeId under that option. */
    val lastLeafBySlot: Map<String, String> = emptyMap()
)

@Serializable
private data class BranchStoreDiskData(
    val version: Int = 1,
    val trees: List<BranchTree> = emptyList()
)

/**
 * Switcher state for a single fork point on the currently displayed conversation.
 */
data class BranchSlotInfo(
    val ownerCascadeId: String,
    val forkStepIndex: Int,
    val displayStepIndex: Int,
    val isFirstUserTurn: Boolean,
    /** 0-based index of the currently active option. */
    val currentIndex: Int,
    /** Total number of options at this fork point (>= 2). */
    val totalCount: Int,
    val prevTargetCascadeId: String?,
    val nextTargetCascadeId: String?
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
     * clears intra-tree [Conversation.parentConversationId] (so forked branches aren't rendered as subagents)
     * and aggregates latest update timestamp / running indicator across branches in the tree.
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
     * Computes every `< current / total >` branch switcher visible on [cascadeId]'s timeline.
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

            val grouped = directChildren.groupBy { groupKeyOf(it) }
            val sortedKeys = grouped.keys.sorted()

            for (gKey in sortedKeys) {
                val isFirst = gKey == FIRST_TURN_GROUP_KEY
                val isCase1: Boolean
                if (nextChild != null) {
                    val nextKey = groupKeyOf(nextChild)
                    if (gKey > nextKey) {
                        // Diverged on owner AFTER our path already left owner at nextKey.
                        continue
                    }
                    isCase1 = (gKey == nextKey)
                } else {
                    isCase1 = false
                }

                val groupChildren = grouped[gKey].orEmpty()
                    .sortedWith(compareBy<BranchNode> { it.createdAt }.thenBy { it.cascadeId })
                if (groupChildren.isEmpty()) continue

                val options = ArrayList<BranchNode>(groupChildren.size + 1)
                options.add(owner)
                options.addAll(groupChildren)

                val activeOption = if (isCase1) nextChild!! else owner
                val currentIndex = options.indexOfFirst { it.cascadeId == activeOption.cascadeId }.coerceAtLeast(0)
                val canonicalStep = if (isFirst) groupChildren.first().forkStepIndex else gKey
                val displayStep = if (isCase1) nextChild!!.ownStartStepIndex else canonicalStep
                val slotPrefix = "${owner.cascadeId}:$gKey:"

                fun resolveLeaf(opt: BranchNode): String {
                    val remembered = tree.lastLeafBySlot[slotPrefix + opt.cascadeId]
                    return if (remembered != null && byId.containsKey(remembered)) remembered else opt.cascadeId
                }

                val prevTarget = if (currentIndex > 0) resolveLeaf(options[currentIndex - 1]) else null
                val nextTarget = if (currentIndex + 1 < options.size) resolveLeaf(options[currentIndex + 1]) else null

                result.add(
                    BranchSlotInfo(
                        ownerCascadeId = owner.cascadeId,
                        forkStepIndex = canonicalStep,
                        displayStepIndex = displayStep,
                        isFirstUserTurn = isFirst,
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

    companion object {
        internal const val FIRST_TURN_GROUP_KEY = Int.MIN_VALUE

        internal fun groupKeyOf(node: BranchNode): Int =
            if (node.isFirstUserTurn) FIRST_TURN_GROUP_KEY else node.forkStepIndex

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
            json.decodeFromString(BranchStoreDiskData.serializer(), text).trees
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
        val payload = BranchStoreDiskData(version = 1, trees = copy)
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
     * Records a new branch [newCascadeId] created by editing or regenerating the turn at
     * [sourceTargetStepIndex] inside [sourceCascadeId], and marks [newCascadeId] as the active leaf.
     */
    fun recordBranch(
        sourceCascadeId: String,
        newCascadeId: String,
        sourceTargetStepIndex: Int,
        newOwnStartStepIndex: Int,
        isFirstUserTurn: Boolean
    ) {
        if (sourceCascadeId.isBlank() || newCascadeId.isBlank() || sourceCascadeId == newCascadeId) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val existingIdx = trees.indexOfFirst { t -> t.nodes.any { it.cascadeId == sourceCascadeId } }
            val baseTree = if (existingIdx >= 0) {
                trees[existingIdx]
            } else {
                BranchTree(
                    treeId = UUID.randomUUID().toString(),
                    rootCascadeId = sourceCascadeId,
                    activeLeafId = sourceCascadeId,
                    nodes = listOf(
                        BranchNode(
                            cascadeId = sourceCascadeId,
                            parentCascadeId = null,
                            forkStepIndex = -1,
                            ownStartStepIndex = -1,
                            isFirstUserTurn = false,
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

            // Walk up to find the canonical owner whose timeline precedes the edited turn.
            var owner = sourceNode
            var canonicalForkStep = sourceTargetStepIndex.coerceAtLeast(0)
            val visited = HashSet<String>()
            while (owner.parentCascadeId != null && visited.add(owner.cascadeId)) {
                val parent = byId[owner.parentCascadeId] ?: break
                val atOwnDivergence = (isFirstUserTurn && owner.isFirstUserTurn) ||
                    (!isFirstUserTurn && !owner.isFirstUserTurn && owner.ownStartStepIndex >= 0 && sourceTargetStepIndex == owner.ownStartStepIndex)
                val beforeOwnDivergence = (isFirstUserTurn && !owner.isFirstUserTurn) ||
                    (!isFirstUserTurn && !owner.isFirstUserTurn && owner.ownStartStepIndex >= 0 && sourceTargetStepIndex < owner.ownStartStepIndex)
                if (atOwnDivergence) {
                    canonicalForkStep = owner.forkStepIndex
                    owner = parent
                    break
                } else if (beforeOwnDivergence) {
                    owner = parent
                } else {
                    break
                }
            }

            val newNode = BranchNode(
                cascadeId = newCascadeId,
                parentCascadeId = owner.cascadeId,
                forkStepIndex = canonicalForkStep,
                ownStartStepIndex = newOwnStartStepIndex.coerceAtLeast(0),
                isFirstUserTurn = isFirstUserTurn,
                createdAt = now
            )

            // First remember sourceCascadeId's deep position on the newly extended tree,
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
     * Reconciles [BranchNode.ownStartStepIndex] with the actual stepIndex emitted by the AGY daemon
     * for [cascadeId] (guards against daemon step-index offsets after fork or fresh cascade init).
     */
    fun syncObservedUserSteps(cascadeId: String, messages: List<ChatMessage>, hasOlderHistory: Boolean) {
        if (messages.isEmpty()) return
        val userSteps = messages.mapNotNull { if (it.role == MessageRole.USER) it.stepIndex else null }
        if (userSteps.isEmpty()) return

        synchronized(lock) {
            val idx = trees.indexOfFirst { t -> t.nodes.any { it.cascadeId == cascadeId } }
            if (idx < 0) return
            val tree = trees[idx]
            val nodeIdx = tree.nodes.indexOfFirst { it.cascadeId == cascadeId }
            if (nodeIdx < 0) return
            val node = tree.nodes[nodeIdx]
            if (node.parentCascadeId == null) return

            val observedStep = when {
                node.isFirstUserTurn -> if (!hasOlderHistory) userSteps.firstOrNull() else null
                node.ownStartStepIndex in userSteps -> null
                else -> userSteps.firstOrNull { it >= node.ownStartStepIndex }
            } ?: return

            if (observedStep == node.ownStartStepIndex) return
            val newNodes = tree.nodes.toMutableList()
            newNodes[nodeIdx] = node.copy(ownStartStepIndex = observedStep)
            trees[idx] = tree.copy(nodes = newNodes)
            publishLocked(persist = true)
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

            val grouped = directChildren.groupBy { BranchStoreSnapshot.groupKeyOf(it) }
            for (gKey in grouped.keys) {
                val activeOptId = if (nextChild != null) {
                    val nextKey = BranchStoreSnapshot.groupKeyOf(nextChild)
                    if (gKey > nextKey) continue
                    if (gKey == nextKey) nextChild.cascadeId else owner.cascadeId
                } else {
                    owner.cascadeId
                }
                val key = "${owner.cascadeId}:$gKey:$activeOptId"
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
    }
}
