package com.nuvio.app.features.collection

/**
 * What a collection shows on Home and on its "see all" grid. One decision, shared by both so the
 * grid can never drift from the row: same folders, same order, same filtering.
 */
object CollectionRowPolicy {

    /** Folders the Home row renders, in render order. A collection with none is not rendered. */
    fun rowFolders(collection: Collection?): List<CollectionFolder> =
        collection?.folders.orEmpty()

    /** The see-all grid lists exactly what the row lists. */
    fun gridFolders(collection: Collection?): List<CollectionFolder> = rowFolders(collection)

    /** The heading offers view-all whenever the row has at least one folder. */
    fun offersViewAll(collection: Collection?): Boolean = rowFolders(collection).isNotEmpty()

    fun findCollection(collections: List<Collection>, collectionId: String): Collection? =
        collections.firstOrNull { it.id == collectionId }

    /** Terminal outcome for the see-all screen: never a spinner. */
    fun resolve(collections: List<Collection>, collectionId: String): CollectionGridState {
        val folders = gridFolders(findCollection(collections, collectionId))
        return if (folders.isEmpty()) CollectionGridState.Empty else CollectionGridState.Folders(folders)
    }
}

sealed interface CollectionGridState {
    /** Collection missing (deleted, unknown id) or without folders. */
    data object Empty : CollectionGridState
    data class Folders(val folders: List<CollectionFolder>) : CollectionGridState
}
