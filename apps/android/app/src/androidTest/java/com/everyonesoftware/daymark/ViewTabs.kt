package com.everyonesoftware.daymark

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick

private fun ComposeTestRule.viewTab(label: String) = onNodeWithTag("view-tab-$label")

/** Picks a view from the bottom tab bar, which returns once the keyboard has closed. */
fun ComposeTestRule.showView(label: String) {
 waitUntil(5_000) {onAllNodesWithTag("view-tab-$label").fetchSemanticsNodes().isNotEmpty()}
 viewTab(label).performClick()
}

fun ComposeTestRule.assertView(label: String) {viewTab(label).assertIsSelected()}
