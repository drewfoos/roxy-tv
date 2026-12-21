package tv.roxy.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tv.roxy.tv.api.Comment
import tv.roxy.tv.api.CommentsPage
import tv.roxy.tv.ui.CommentWords
import tv.roxy.tv.ui.CommentsSource
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * What people wrote about an episode at Trakt, on the episode's page: a "Comments" row
 * that opens in place. Closed, nothing is asked: opening an episode's comments is what
 * tells Trakt (through the server) which episode it is, so it happens when the viewer
 * asks for them and not for every episode played. Open, the list follows the episode on
 * the page (autoplay moves it on). A spoiler is not on the screen until it is tapped, and
 * a comment's text is shown as the characters it is.
 */
@Composable
fun PhoneComments(itemId: String, source: CommentsSource, admin: Boolean, open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    var sort by rememberSaveable { mutableStateOf(CommentsPage.SORTS.first()) }
    var first by remember(itemId, sort) { mutableStateOf<CommentsPage?>(null) }
    var more by remember(itemId, sort) { mutableStateOf<List<Comment>>(emptyList()) }
    // The page wanted, and the last one that arrived: closing and opening the row asks for nothing again.
    var wanted by remember(itemId, sort) { mutableIntStateOf(1) }
    var have by remember(itemId, sort) { mutableIntStateOf(0) }
    var failed by remember(itemId, sort) { mutableStateOf(false) }
    var busy by remember(itemId, sort) { mutableStateOf(false) }
    var tries by remember(itemId, sort) { mutableIntStateOf(0) }

    // One ask at a time, for the episode and order on the page now: a change of either
    // ends the ask before it (its answer would be about something else).
    LaunchedEffect(itemId, sort, open, wanted, tries) {
        if (!open || have >= wanted) return@LaunchedEffect
        busy = true
        failed = false
        try {
            val got = source.comments(itemId, sort, wanted)
            if (wanted == 1) first = got else more = more + got.comments
            have = wanted
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            if (wanted > 1) wanted = have.coerceAtLeast(1) // "Show more" is offered again
        } finally {
            busy = false
        }
    }

    val page = first
    val all = remember(page, more) { CommentWords.joined(page?.comments.orEmpty(), more) }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onToggle).testTag("comments-toggle").padding(horizontal = PhonePad, vertical = 12.dp),
        ) {
            Text("Comments", fontSize = 18.sp, color = RoxyColors.onBackground)
            if (open && page != null && page.total > 0) Text("${page.total}", fontSize = 14.sp, color = RoxyColors.muted, modifier = Modifier.padding(start = 10.dp).testTag("comments-count"))
            Spacer(Modifier.weight(1f))
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = if (open) "Hide the comments" else "Show the comments", tint = RoxyColors.muted, modifier = Modifier.size(24.dp))
        }
        if (!open) return@Column
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad)) {
            when {
                page == null && failed -> Failed { tries++ }
                page == null -> Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) { LoadingCircle(26.dp, tag = "comments-loading") }
                else -> {
                    CommentWords.line(page, admin)?.let { Text(it, fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.muted, modifier = Modifier.padding(bottom = 10.dp).testTag("comments-line")) }
                    if (all.size > 1) SortChips(page.sorts.ifEmpty { CommentsPage.SORTS }, sort) { sort = it }
                    all.forEach { c -> androidx.compose.runtime.key(c.id) { CommentRow(c, source) } }
                    if (failed) Failed { tries++; wanted = have + 1 }
                    else if (have < page.pages) GreyButton(if (busy) "Loading" else "Show more comments", loading = busy, modifier = Modifier.padding(top = 14.dp).testTag("comments-more")) { if (!busy) wanted = have + 1 }
                    val uri = LocalUriHandler.current
                    CommentWords.traktLink(page.url)?.let { link ->
                        Text(
                            "From Trakt: see this episode there", fontSize = 13.sp, color = RoxyColors.muted,
                            modifier = Modifier.padding(top = 16.dp).clickable(role = Role.Button) { runCatching { uri.openUri(link) } }.testTag("comments-from"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Failed(onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 10.dp)) {
        Text("The comments could not be loaded.", fontSize = 14.sp, color = RoxyColors.muted, modifier = Modifier.testTag("comments-failed"))
        Text("Try again", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = ShowsColors.accent, modifier = Modifier.padding(start = 12.dp).clickable(role = Role.Button, onClick = onRetry).testTag("comments-retry"))
    }
}

/** The orders the list can be in, as a row of chips (no menu: nothing of the page's own opens over the player). */
@Composable
private fun SortChips(sorts: List<String>, current: String, onPick: (String) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp)) {
        sorts.forEach { s ->
            val on = s == current
            Text(
                CommentWords.sortLabel(s), fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                color = if (on) Color.Black else RoxyColors.onBackground,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (on) RoxyColors.onBackground else ButtonGrey)
                    .clickable(role = Role.Tab) { if (!on) onPick(s) }
                    .semantics { selected = on }
                    .testTag("comments-sort-$s")
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
        }
    }
}

private val SpoilerGrey = Color(0xFF3A3A44)

/** The circle that stands for a writer: their first letter on their colour. */
@Composable
private fun Avatar(name: String, size: androidx.compose.ui.unit.Dp) {
    val a = remember(name) { CommentWords.avatar(name) }
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(Color.hsl(a.hue.toFloat(), 0.42f, 0.36f)).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) { Text(a.letter, fontSize = if (size >= 36.dp) 15.sp else 11.sp, fontWeight = FontWeight.Bold, color = Color.White) }
}

/**
 * One comment, laid out as the comment section people know best lays them out: the
 * writer's circle, then name and "5 years ago", the text (four lines, then "Read more"
 * and "Show less"), its likes beside a thumb, and a toggle that opens and closes replies.
 */
@Composable
private fun CommentRow(c: Comment, source: CommentsSource, reply: Boolean = false) {
    // A comment marked as a spoiler is covered whole; one with spoiler parts covers those.
    var whole by rememberSaveable(c.id) { mutableStateOf(!c.spoiler) }
    var parts by rememberSaveable(c.id) { mutableStateOf(false) }
    // Folded to four lines until "Read more"; whether it is longer than that is what the text's own layout says.
    var unfolded by rememberSaveable(c.id) { mutableStateOf(false) }
    var long by remember(c.id) { mutableStateOf(false) }
    var replies by remember(c.id) { mutableStateOf<List<Comment>?>(null) }
    var repliesOpen by rememberSaveable(c.id) { mutableStateOf(false) }
    var asking by remember(c.id) { mutableStateOf(false) }
    var repliesFailed by remember(c.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = if (reply) 6.dp else 8.dp).testTag("comment-${c.id}")) {
        Avatar(c.user, if (reply) 24.dp else 36.dp)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.user, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                val facts = listOfNotNull(CommentWords.ago(c.createdAt).takeIf { it.isNotEmpty() }, c.rating?.let { "rated it $it/10" }, if (c.review) "review" else null)
                if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), fontSize = 12.sp, color = RoxyColors.muted, maxLines = 1, modifier = Modifier.padding(start = 8.dp).testTag("comment-when-${c.id}"))
            }
            if (!whole) {
                Text(
                    "This comment has spoilers. Show it", fontSize = 13.sp, color = RoxyColors.onBackground,
                    modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(18.dp)).background(ButtonGrey).clickable(role = Role.Button) { whole = true }.testTag("comment-cover-${c.id}").padding(horizontal = 14.dp, vertical = 8.dp),
                )
            } else {
                val shown = CommentWords.text(c.parts, uncovered = parts)
                if (shown.isNotEmpty()) Text(
                    buildAnnotatedString {
                        shown.forEach { s ->
                            when {
                                s.covered -> withStyle(SpanStyle(background = SpoilerGrey, color = RoxyColors.muted, fontSize = 13.sp)) { append(s.text) }
                                s.wasSpoiler -> withStyle(SpanStyle(background = Color.White.copy(alpha = 0.08f))) { append(s.text) }
                                else -> append(s.text)
                            }
                        }
                    },
                    fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.onBackground.copy(alpha = 0.95f),
                    maxLines = if (unfolded) Int.MAX_VALUE else CommentWords.CLAMP_LINES, overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!unfolded) long = it.hasVisualOverflow },
                    modifier = Modifier.padding(top = 2.dp).testTag("comment-text-${c.id}"),
                )
                if (long || unfolded) Text(
                    if (unfolded) "Show less" else "Read more", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted,
                    modifier = Modifier.padding(top = 2.dp).clickable(role = Role.Button) { unfolded = !unfolded }.testTag("comment-more-${c.id}"),
                )
                if (!parts && CommentWords.hasSpoilerParts(c)) Text(
                    "Show the spoiler", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = ShowsColors.accent,
                    modifier = Modifier.padding(top = 6.dp).clickable(role = Role.Button) { parts = true }.testTag("comment-spoiler-${c.id}"),
                )
            }
            // Likes: a thumb and a short count (read out in full).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp).clearAndSetSemantics { contentDescription = CommentWords.likes(c.likes) ?: "No likes"; testTag = "comment-likes-${c.id}" },
            ) {
                Icon(Icons.Outlined.ThumbUp, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(15.dp))
                if (c.likes > 0) Text(CommentWords.compact(c.likes), fontSize = 12.sp, color = RoxyColors.muted, modifier = Modifier.padding(start = 6.dp))
            }
            // The replies toggle: opening asks once; after that it only shows and hides what was read.
            CommentWords.replies(c.replies)?.let { count ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(18.dp))
                        .clickable(role = Role.Button, enabled = !asking) {
                            when {
                                repliesOpen -> repliesOpen = false
                                replies != null -> repliesOpen = true
                                else -> {
                                    asking = true
                                    repliesFailed = false
                                    scope.launch {
                                        try {
                                            replies = source.replies(c.id).comments
                                            repliesOpen = true
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            repliesFailed = true
                                        } finally {
                                            asking = false
                                        }
                                    }
                                }
                            }
                        }
                        .semantics { stateDescription = if (repliesOpen) "Open" else "Closed" }
                        .testTag("comment-replies-${c.id}").padding(vertical = 8.dp).padding(end = 14.dp),
                ) {
                    if (asking) LoadingCircle(16.dp, tag = "comment-replies-loading-${c.id}")
                    else Icon(if (repliesOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = ShowsColors.accent, modifier = Modifier.size(20.dp))
                    Text(if (repliesFailed) "Replies could not be loaded. Try again" else count, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, modifier = Modifier.padding(start = 6.dp))
                }
            }
            if (repliesOpen) replies?.takeIf { it.isNotEmpty() }?.let { list ->
                Column(modifier = Modifier.testTag("comment-replies-of-${c.id}")) { list.forEach { r -> androidx.compose.runtime.key(r.id) { CommentRow(r, source, reply = true) } } }
            }
        }
    }
}
