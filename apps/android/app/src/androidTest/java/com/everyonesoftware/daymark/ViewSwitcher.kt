package com.everyonesoftware.daymark

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick

/** Picks a view from the dropdown under the header title. */
fun ComposeTestRule.showView(label: String) {
 onNodeWithTag("view-switcher").performClick()
 onNodeWithTag("view-option-$label").performClick()
}
