package com.nuvio.app.features.collection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CollectionRowPolicyTest {
    private fun collection(id: String, vararg folderIds: String) = Collection(
        id = id,
        title = "Collection $id",
        folders = folderIds.map { CollectionFolder(id = it, title = "Folder $it") },
    )

    @Test
    fun `view all is offered when the row has at least one folder`() {
        assertTrue(CollectionRowPolicy.offersViewAll(collection("c", "a")), "one folder")
        assertTrue(CollectionRowPolicy.offersViewAll(collection("c", "a", "b", "c")), "many folders")
    }

    @Test
    fun `view all is not offered for an empty or missing collection`() {
        assertFalse(CollectionRowPolicy.offersViewAll(collection("c")), "empty collection")
        assertFalse(CollectionRowPolicy.offersViewAll(null), "missing collection")
    }

    @Test
    fun `grid list equals row list in the same order`() {
        val c = collection("c", "z", "a", "m", "b")
        assertEquals(CollectionRowPolicy.rowFolders(c), CollectionRowPolicy.gridFolders(c), "grid equals row")
        assertEquals(listOf("z", "a", "m", "b"), CollectionRowPolicy.gridFolders(c).map { it.id }, "order kept")
    }

    @Test
    fun `resolve returns the folders of the matching collection`() {
        val all = listOf(collection("one", "a"), collection("two", "x", "y"))
        val state = CollectionRowPolicy.resolve(all, "two")
        assertEquals(
            CollectionGridState.Folders(all[1].folders),
            state,
            "folders of collection two",
        )
    }

    @Test
    fun `unknown collection id gives the empty state`() {
        val all = listOf(collection("one", "a"))
        assertEquals(CollectionGridState.Empty, CollectionRowPolicy.resolve(all, "gone"), "unknown id")
        assertEquals(CollectionGridState.Empty, CollectionRowPolicy.resolve(emptyList(), "one"), "no collections")
    }

    @Test
    fun `collection with no folders gives the empty state`() {
        assertEquals(
            CollectionGridState.Empty,
            CollectionRowPolicy.resolve(listOf(collection("one")), "one"),
            "empty collection",
        )
    }
}
