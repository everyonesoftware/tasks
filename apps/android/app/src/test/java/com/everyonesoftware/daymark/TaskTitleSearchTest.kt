package com.everyonesoftware.daymark

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskTitleSearchTest {
 private fun match(query: String, title: String) = TaskTitleSearch(query).match(title)

 @Test fun tokensUseLettersDigitsAndMarksAndKeepOriginalUtf16Offsets() {
  assertEquals(listOf(3 until 7, 8 until 9), match("７ / 𐐨E\u0301", "🌿 𐐀e\u0301—７植"))
  assertEquals(listOf(1 until 4), match("b2c", "ab2cd"))
  assertEquals(emptyList<IntRange>(), match("   ", "Any title"))
 }

 @Test fun symbolOnlyQueriesKeepLiteralSearchAndHighlightTheFirstMatch() {
  assertEquals(listOf(7 until 9), match("  📅  ", "Review 📅 and 📅"))
  assertEquals(null, match("!?", "Any title"))
 }

 @Test fun exactSubstringsBeatEarlierFuzzyPrefixesAndUseTheFirstExactWord() {
  assertEquals(listOf(9 until 14), match("plant", "Plank eggplants plants"))
  assertEquals(listOf(1 until 4), match("ana", "banana bandana"))
 }

 @Test fun everyTokenMustMatchAndOverlappingOrAdjacentSpansCoalesce() {
  assertEquals(listOf(0 until 5), match("er wat ate", "Watering"))
  assertEquals(null, match("water zz", "Water plants"))
  assertEquals(null, match("atw", "Sea-water"))
 }

 @Test fun insertionDeletionSubstitutionAndAdjacentTranspositionMatchPrefixes() {
  for (query in listOf("plxnts", "plnts", "plaants", "plnats")) {
   assertEquals(query,listOf(0 until 6),match(query,"Plantside"))
  }
  assertEquals(null,match("zzabc","Dyzabc"))
  assertEquals(null,match("caqrst","abcqrst"))
 }

 @Test fun fuzzyLengthBoundsUseCodePointsAndShortTokensRequireExactMatches() {
  assertEquals(null,match("pl","clants"))
  assertEquals(null,match("plxyz","plants"))
  assertEquals(listOf(0 until 6),match("plaxys","plants"))
  assertEquals(null,match("pxyxys","plants"))
  assertEquals(null,match("𐐨z","𐐀y"))
 }

 @Test fun fuzzyTiesPreferClosestPrefixLengthThenTitleOrder() {
  assertEquals(listOf(5 until 10),match("abcde","abcd abcdf"))
  assertEquals(listOf(0 until 5),match("abcde","abcdf abcdg"))
  assertEquals(listOf(7 until 13),match("abcxyz","abcyxq abcxyw"))
 }
}
