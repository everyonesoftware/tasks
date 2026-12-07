package com.everyonesoftware.daymark

import kotlin.math.abs

private val titleWordPattern = Regex("[\\p{L}\\p{Nd}\\p{M}]+")

/** Search in Unicode code points; return ranges in the untouched title's UTF-16 offsets. */
internal class TaskTitleSearch(query: String) {
 private val text = query.trim()
 private val tokens = words(text).map { it.characters }.distinctBy { it.asList() }
 val isEmpty: Boolean get() = text.isEmpty()

 // Null rejects the title; an empty list is an inactive query.
 fun match(title: String): List<IntRange>? {
  if (isEmpty) return emptyList()
  if (tokens.isEmpty()) {
   val start = title.indexOf(text, ignoreCase = true)
   return if (start < 0) null else listOf(start until (start + text.length))
  }
  val words = words(title)
  val matches = tokens.map { token -> exactMatch(token, words) ?: fuzzyMatch(token, words) ?: return null }.sortedBy { it.first }
  val merged = mutableListOf(matches.first())
  for (span in matches.drop(1)) {
   val previous = merged.last()
   if (span.first <= previous.last + 1) merged[merged.lastIndex] = previous.first..maxOf(previous.last, span.last)
   else merged.add(span)
  }
  return merged
 }

 private fun exactMatch(token: IntArray, words: List<TitleWord>): IntRange? {
  for (word in words) {
   for (start in 0..(word.characters.size - token.size)) {
    if (token.indices.all { word.characters[start + it] == token[it] }) return word.span(start, start + token.size)
   }
  }
  return null
 }

 private fun fuzzyMatch(token: IntArray, words: List<TitleWord>): IntRange? {
  if (token.size < 3) return null
  val limit = if (token.size < 6) 1 else 2
  val shortest = token.size - limit
  var best: IntRange? = null
  var bestDistance = limit + 1
  var bestLengthGap = Int.MAX_VALUE
  for (word in words) {
   val longest = minOf(word.characters.size, token.size + limit)
   if (longest < shortest) continue
   val distances = prefixDistances(token, word.characters, longest, limit)
   for (length in shortest..longest) {
    val distance = distances[length]
    val lengthGap = abs(length - token.size)
    if (distance > limit || distance > bestDistance || (distance == bestDistance && lengthGap >= bestLengthGap)) continue
    best = word.span(0, length)
    bestDistance = distance
    bestLengthGap = lengthGap
   }
  }
  return best
 }
}

// One banded OSA pass scores all candidate prefixes. The third row allows an adjacent swap.
private fun prefixDistances(token: IntArray, word: IntArray, width: Int, limit: Int): IntArray {
 val outsideBand = limit + 1
 var older = IntArray(width + 1)
 var previous = IntArray(width + 1) { minOf(it, outsideBand) }
 var current = IntArray(width + 1)
 for (i in 1..token.size) {
  current[0] = minOf(i, outsideBand)
  val first = maxOf(1, i - limit)
  val last = minOf(width, i + limit)
  // Move the band without reinitializing each rolling row.
  if (first > 1) current[first - 1] = outsideBand
  if (last < width) current[last + 1] = outsideBand
  for (j in first..last) {
   val substitution = previous[j - 1] + if (token[i - 1] == word[j - 1]) 0 else 1
   current[j] = minOf(substitution, previous[j] + 1, current[j - 1] + 1)
   if (i > 1 && j > 1 && token[i - 1] == word[j - 2] && token[i - 2] == word[j - 1]) {
    current[j] = minOf(current[j], older[j - 2] + 1)
   }
  }
  val reusable = older
  older = previous
  previous = current
  current = reusable
 }
 return previous
}

private class TitleWord(val characters: IntArray, private val offsets: IntArray) {
 fun span(start: Int, end: Int) = offsets[start] until offsets[end]
}

private fun words(text: String): List<TitleWord> = titleWordPattern.findAll(text).map { match ->
 val start = match.range.first
 val count = text.codePointCount(start, match.range.last + 1)
 val offsets = IntArray(count + 1)
 offsets[0] = start
 val characters = IntArray(count) { index ->
  val codePoint = text.codePointAt(offsets[index])
  offsets[index + 1] = offsets[index] + Character.charCount(codePoint)
  Character.toLowerCase(Character.toUpperCase(codePoint))
 }
 TitleWord(characters, offsets)
}.toList()
