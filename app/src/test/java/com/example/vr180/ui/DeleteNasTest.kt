package com.example.vr180.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.example.vr180.data.ProfileStore
import com.example.vr180.model.SmbConnection
import com.example.vr180.model.SmbProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Deleting a NAS connection removes its password and bookmarks, so both places must ask first. */
@RunWith(RobolectricTestRunner::class)
class DeleteNasTest {
    @get:Rule val compose = createComposeRule()

    private val store by lazy { ProfileStore(RuntimeEnvironment.getApplication()) }
    private val nas = SmbProfile("nas-1", "Living room NAS", SmbConnection("192.168.1.20", "video", "me", "secret"))
    private val other = SmbProfile("nas-2", "Office", SmbConnection("192.168.1.30", "video"))

    @Before fun saveProfiles() { store.saveSmbProfiles(listOf(nas, other)) }

    private fun savedIds() = store.loadSmbProfiles().map { it.id }

    @Test fun homeAsksBeforeDeleting() {
        compose.setContent { MaterialTheme { HomeScreen(store, editNas = {}, openSource = {}) } }

        chooseDeleteOnHome()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(listOf("nas-1", "nas-2"), savedIds())

        chooseDeleteOnHome()
        assertEquals(listOf("nas-1", "nas-2"), savedIds())
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf("nas-2"), savedIds())
    }

    private fun chooseDeleteOnHome() {
        compose.onNodeWithText("Living room NAS", substring = true).performTouchInput { longClick() }
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete “Living room NAS”?").assertExists()
    }

    @Test fun editScreenAsksBeforeDeleting() {
        var done = false
        compose.setContent { MaterialTheme { SmbEditScreen(store, nas.id, onDone = { done = true }) } }

        compose.onNodeWithText("Delete").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertFalse(done)
        assertEquals(listOf("nas-1", "nas-2"), savedIds())

        compose.onNodeWithText("Delete").performScrollTo().performClick()
        compose.onNodeWithText("Delete “Living room NAS”?").assertExists()
        // The page's own Delete button is still behind the dialog
        compose.onNode(hasText("Delete") and
            hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertTrue(done)
        assertEquals(listOf("nas-2"), savedIds())
    }
}
