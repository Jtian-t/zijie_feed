package com.example.minifeed.feed

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.getSystemService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import com.example.minifeed.data.FeedItem
import com.example.minifeed.data.LocalSocialState
import com.example.minifeed.data.LocalSocialStore
import com.example.minifeed.playback.FeedPageHandle
import com.example.minifeed.playback.FeedPlaybackState
import com.example.minifeed.playback.PlayerSlotCoordinator
import com.example.minifeed.util.dp
import com.example.minifeed.util.formatDuration
import com.example.minifeed.util.hitTestRaw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

@UnstableApi
class VideoFeedAdapter(
    private val items: List<FeedItem>,
    private val coordinator: PlayerSlotCoordinator,
    private val socialStore: LocalSocialStore,
    scope: CoroutineScope,
    private val onSwipePage: (Int, Int) -> Unit
) : RecyclerView.Adapter<VideoFeedAdapter.VideoViewHolder>() {
    private val attached = mutableSetOf<VideoViewHolder>()
    private val socialStates = mutableMapOf<String, LocalSocialState>()
    private var playbackState = FeedPlaybackState()

    init {
        setHasStableIds(true)
        scope.launch {
            coordinator.state.collect { state ->
                playbackState = state
                attached.forEach { it.render(state) }
            }
        }
    }

    override fun getItemCount(): Int = items.size
    override fun getItemId(position: Int): Long = items[position].stableId

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        return VideoViewHolder(
            view = VideoPageView(parent.context),
            coordinator = coordinator,
            socialStore = socialStore,
            socialStates = socialStates,
            onSwipePage = onSwipePage
        )
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        holder.bind(position, items[position])
        holder.render(playbackState)
    }

    override fun onViewAttachedToWindow(holder: VideoViewHolder) {
        super.onViewAttachedToWindow(holder)
        attached += holder
        val position = holder.bindingAdapterPosition
        if (position != RecyclerView.NO_POSITION) {
            coordinator.attachPage(holder.handle(position))
        }
    }

    override fun onViewDetachedFromWindow(holder: VideoViewHolder) {
        super.onViewDetachedFromWindow(holder)
        attached -= holder
        holder.resetSpeed()
        val position = holder.bindingAdapterPosition
        if (position != RecyclerView.NO_POSITION) coordinator.detachPage(position)
    }

    class VideoViewHolder(
        private val view: VideoPageView,
        private val coordinator: PlayerSlotCoordinator,
        private val socialStore: LocalSocialStore,
        private val socialStates: MutableMap<String, LocalSocialState>,
        private val onSwipePage: (Int, Int) -> Unit
    ) : RecyclerView.ViewHolder(view) {
        private var item: FeedItem? = null
        private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private var longPressed = false
        private var swipeHandled = false
        private var speedActive = false
        private var userSeeking = false
        private var activeResourceId: String? = null

        private val longPressRunnable = Runnable {
            val bound = item
            if (!moved && !longPressed && !userSeeking && bound?.resource?.id == activeResourceId) {
                longPressed = true
                speedActive = true
                coordinator.setSpeed(LONG_PRESS_SPEED)
                view.showSpeed(LONG_PRESS_SPEED, visible = true)
            }
        }

        fun bind(position: Int, item: FeedItem) {
            this.item = item
            userSeeking = false
            resetSpeed()
            val resource = item.resource
            view.title.text = resource.title
            view.author.text = "@${resource.author}"
            view.badge.text = "${resource.sourceType}  ${if (resource.verified) "Verified" else "Seed"}"
            view.license.text = resource.license
            val social = socialStates.getOrPut(resource.id) { socialStore.load(resource.id) }
            view.renderSocial(social)
            view.likeButton.setOnClickListener {
                val current = socialStates[resource.id] ?: socialStore.load(resource.id)
                val next = current.copy(
                    liked = !current.liked,
                    likeCount = (current.likeCount + if (current.liked) -1 else 1).coerceAtLeast(0)
                )
                socialStates[resource.id] = next
                socialStore.save(resource.id, next)
                view.renderSocial(next)
            }
            view.commentButton.setOnClickListener {
                view.showComments(socialStates[resource.id] ?: socialStore.load(resource.id))
            }
            view.closeComments.setOnClickListener { view.hideComments() }
            view.sendComment.setOnClickListener { submitComment(resource.id) }
            view.commentInput.setOnEditorActionListener(null)
            view.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        view.time.text = "${progress.toLong().formatDuration()} / ${seekBar.max.toLong().formatDuration()}"
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    userSeeking = true
                    resetSpeed()
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    userSeeking = false
                    coordinator.seekTo(seekBar.progress.toLong())
                }
            })
            view.touchHandler = ::handleTouch
        }

        private fun submitComment(resourceId: String) {
            val text = view.commentInput.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) return
            val current = socialStates[resourceId] ?: socialStore.load(resourceId)
            val next = current.copy(comments = current.comments + text)
            socialStates[resourceId] = next
            socialStore.save(resourceId, next)
            view.commentInput.text?.clear()
            view.renderSocial(next)
            view.showComments(next, focusInput = false)
        }

        fun handle(position: Int = bindingAdapterPosition): FeedPageHandle {
            val bound = item ?: error("Holder is not bound")
            return FeedPageHandle(position, bound, view.playerView)
        }

        fun render(state: FeedPlaybackState) {
            val bound = item ?: return
            val active = bound.resource.id == state.activeResourceId
            activeResourceId = state.activeResourceId
            val loadingActive = active && state.playWhenReady && (state.preparing || state.buffering)
            val pausedActive = active && !state.playWhenReady && state.error == null
            view.loading.visibility = if (loadingActive) View.VISIBLE else View.GONE
            view.centerIndicator.visibility = when {
                active && state.error != null -> View.VISIBLE
                pausedActive -> View.VISIBLE
                active && !state.playing && !state.preparing && !state.buffering -> View.VISIBLE
                else -> View.GONE
            }
            view.centerIndicator.text = state.error ?: if (active) "已暂停" else ""
            val duration = if (active) state.durationMs else bound.resource.durationMs
            val position = if (active) state.positionMs else 0L
            val bufferedEnd = if (active) {
                maxOf(state.fastSeekableEndMs, state.activeAheadPreloadEndMs)
            } else {
                0L
            }
            view.seekBar.max = duration.coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            if (!userSeeking) {
                view.seekBar.progress = position.coerceIn(0L, view.seekBar.max.toLong()).toInt()
            }
            view.seekBar.secondaryProgress = bufferedEnd
                .coerceIn(0L, view.seekBar.max.toLong())
                .toInt()
            view.time.text = "${position.formatDuration()} / ${duration.formatDuration()}"
            if (!speedActive) view.showSpeed(state.speed, active && abs(state.speed - 1f) > 0.01f)
            view.discovery.text = listOf(state.discoverySummary, state.cacheBudgetSummary)
                .filter { it.isNotBlank() }
                .joinToString("  ")
        }

        fun resetSpeed() {
            view.removeCallbacks(longPressRunnable)
            if (speedActive) coordinator.setSpeed(1f)
            speedActive = false
            longPressed = false
            moved = false
            swipeHandled = false
            view.showSpeed(1f, visible = false)
        }

        private fun handleTouch(event: MotionEvent): Boolean {
            if (!view.canHandleFeedGesture(event.rawX, event.rawY)) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    moved = false
                    longPressed = false
                    swipeHandled = false
                    view.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (!moved && maxOf(abs(dx), abs(dy)) > touchSlop * MOVE_CANCEL_MULTIPLIER) {
                        moved = true
                        view.removeCallbacks(longPressRunnable)
                    }
                    if (!speedActive && !swipeHandled && abs(dy) > touchSlop * 4 && abs(dy) > abs(dx) * 1.2f) {
                        val direction = if (dy < 0f) 1 else -1
                        onSwipePage(bindingAdapterPosition, direction)
                        swipeHandled = true
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(longPressRunnable)
                    if (speedActive) {
                        coordinator.setSpeed(1f)
                        speedActive = false
                        view.showSpeed(1f, visible = false)
                    } else if (!moved && !longPressed && !swipeHandled) {
                        coordinator.togglePlayback()
                    }
                    moved = false
                    longPressed = false
                    swipeHandled = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    resetSpeed()
                    return true
                }
            }
            return true
        }

        private companion object {
            const val LONG_PRESS_SPEED = 2f
            const val MOVE_CANCEL_MULTIPLIER = 4
        }
    }
}

@UnstableApi
class VideoPageView(context: Context) : FrameLayout(context) {
    var touchHandler: ((MotionEvent) -> Boolean)? = null
    val playerView = PlayerView(context)
    val title = TextView(context)
    val author = TextView(context)
    val badge = TextView(context)
    val license = TextView(context)
    val discovery = TextView(context)
    val time = TextView(context)
    val seekBar = SeekBar(context)
    val likeButton = TextView(context)
    val likeCount = TextView(context)
    val commentButton = TextView(context)
    val commentCount = TextView(context)
    val loading = ProgressBar(context)
    val centerIndicator = TextView(context)
    val speedBadge = TextView(context)
    val commentsPanel = LinearLayout(context)
    val commentsList = LinearLayout(context)
    val commentInput: EditText = CommentEditText(context)
    val sendComment = TextView(context)
    val closeComments = TextView(context)
    private val bottomOverlayView = bottomOverlay()
    private val sideActionsView = sideActions()
    private var systemLeftInset = 0
    private var systemTopInset = 0
    private var systemRightInset = 0
    private var systemBottomInset = 0
    private var imeBottomInset = 0

    init {
        layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setBackgroundColor(Color.BLACK)
        clipChildren = false
        clipToPadding = false

        playerView.useController = false
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        playerView.setShutterBackgroundColor(Color.BLACK)
        playerView.subtitleView?.visibility = View.GONE
        addView(playerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))

        addView(bottomOverlayView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        addView(time, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM))
        addView(seekBar, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(44), Gravity.BOTTOM))
        addView(sideActionsView, LayoutParams(context.dp(76), LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM))

        loading.indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        addView(loading, LayoutParams(context.dp(48), context.dp(48), Gravity.CENTER).apply {
            loading.visibility = View.GONE
        })

        centerIndicator.setTextColor(Color.WHITE)
        centerIndicator.textSize = 16f
        centerIndicator.gravity = Gravity.CENTER
        centerIndicator.setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
        centerIndicator.background = rounded(0xA6000000.toInt(), context.dp(8).toFloat())
        addView(centerIndicator, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            centerIndicator.visibility = View.GONE
        })

        speedBadge.setTextColor(Color.WHITE)
        speedBadge.textSize = 22f
        speedBadge.gravity = Gravity.CENTER
        speedBadge.background = rounded(0xB5000000.toInt(), context.dp(8).toFloat())
        addView(speedBadge, LayoutParams(context.dp(112), context.dp(64), Gravity.CENTER).apply {
            speedBadge.visibility = View.GONE
        })

        addView(commentsSheet(), LayoutParams(LayoutParams.MATCH_PARENT, context.dp(340), Gravity.BOTTOM))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            applyInsets(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom,
                imeBottom = ime.bottom
            )
            insets
        }
        post {
            updateChromeLayout()
            ViewCompat.requestApplyInsets(this)
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        updateChromeLayout()
        refreshCommentsPanelLayout()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (commentsPanel.visibility == View.VISIBLE && commentsPanel.hitTestRaw(event.rawX, event.rawY)) {
            parent?.requestDisallowInterceptTouchEvent(true)
            return super.dispatchTouchEvent(event)
        }
        return touchHandler?.invoke(event) == true || super.dispatchTouchEvent(event)
    }

    fun renderSocial(state: LocalSocialState) {
        likeButton.text = if (state.liked) HEART_FILLED else HEART_OUTLINE
        likeButton.setTextColor(if (state.liked) LIKE else Color.WHITE)
        likeButton.background = if (state.liked) {
            oval(0x30FF3B5F, context.dp(28).toFloat(), LIKE, context.dp(1))
        } else {
            oval(0x66000000, context.dp(28).toFloat(), 0x44FFFFFF, context.dp(1))
        }
        likeCount.text = state.likeCount.toString()
        commentCount.text = state.comments.size.toString()
        if (commentsPanel.visibility == View.VISIBLE) showComments(state)
    }

    fun showSpeed(speed: Float, visible: Boolean) {
        speedBadge.text = if (speed >= 1.95f) "2.0x" else "%.2gx".format(speed)
        speedBadge.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun showComments(state: LocalSocialState, focusInput: Boolean = true) {
        commentsList.removeAllViews()
        if (state.comments.isEmpty()) {
            commentsList.addView(commentRow("暂无评论，来说点什么"))
        } else {
            state.comments.forEachIndexed { index, text ->
                commentsList.addView(commentRow("${index + 1}. $text"))
            }
        }
        commentsPanel.visibility = View.VISIBLE
        commentsPanel.bringToFront()
        commentsPanel.requestDisallowInterceptTouchEvent(true)
        refreshCommentsPanelLayout()
        if (focusInput) {
            commentInput.post {
                commentInput.requestFocus()
                context.getSystemService<InputMethodManager>()
                    ?.showSoftInput(commentInput, InputMethodManager.SHOW_IMPLICIT)
            }
            commentInput.postDelayed({
                commentInput.requestFocus()
                context.getSystemService<InputMethodManager>()
                    ?.showSoftInput(commentInput, InputMethodManager.SHOW_FORCED)
            }, 120L)
        }
    }

    fun hideComments() {
        commentsPanel.visibility = View.GONE
        context.getSystemService<InputMethodManager>()
            ?.hideSoftInputFromWindow(commentInput.windowToken, 0)
        commentInput.clearFocus()
        commentInput.text?.clear()
    }

    fun canHandleFeedGesture(rawX: Float, rawY: Float): Boolean {
        return !seekBar.hitTestRaw(rawX, rawY) &&
            !sideActionsView.hitTestRaw(rawX, rawY) &&
            !likeButton.hitTestRaw(rawX, rawY) &&
            !commentButton.hitTestRaw(rawX, rawY) &&
            !commentsPanel.hitTestRaw(rawX, rawY)
    }

    private fun bottomOverlay(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0xC4000000.toInt())
            )
            title.setTextColor(Color.WHITE)
            title.setTypeface(null, Typeface.BOLD)
            title.maxLines = 2
            title.ellipsize = TextUtils.TruncateAt.END
            author.setTextColor(0xFFD7DEE8.toInt())
            author.maxLines = 1
            author.ellipsize = TextUtils.TruncateAt.END
            badge.setTextColor(ACCENT)
            badge.maxLines = 1
            license.setTextColor(0xCCFFFFFF.toInt())
            license.maxLines = 1
            license.ellipsize = TextUtils.TruncateAt.END
            discovery.setTextColor(0xB8FFFFFF.toInt())
            discovery.maxLines = 1
            time.setTextColor(Color.WHITE)
            time.gravity = Gravity.END
            time.includeFontPadding = false
            seekBar.progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            seekBar.secondaryProgressTintList = android.content.res.ColorStateList.valueOf(PRELOAD_ACCENT)
            seekBar.thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            seekBar.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66FFFFFF)
            seekBar.splitTrack = false
            seekBar.thumbOffset = 0
            addView(title)
            addView(author)
            addView(badge)
            addView(license)
            addView(discovery)
        }
    }

    private fun sideActions(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            configureHeartAction(likeButton, likeCount)
            configureTextAction(commentButton, commentCount, "评论")
            addView(actionColumn(likeButton, likeCount))
            addView(actionColumn(commentButton, commentCount))
        }
    }

    private fun actionColumn(label: TextView, count: TextView): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = context.dp(62)
            minimumHeight = context.dp(76)
            setPadding(0, context.dp(8), 0, context.dp(8))
            addView(label, LinearLayout.LayoutParams(context.dp(56), context.dp(56)))
            addView(count, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun configureHeartAction(label: TextView, count: TextView) {
        label.text = HEART_OUTLINE
        label.gravity = Gravity.CENTER
        label.textSize = 32f
        label.typeface = Typeface.DEFAULT_BOLD
        label.includeFontPadding = false
        label.setTextColor(Color.WHITE)
        label.background = oval(0x66000000, context.dp(28).toFloat(), 0x44FFFFFF, context.dp(1))
        label.isClickable = true
        label.isFocusable = true
        count.gravity = Gravity.CENTER
        count.textSize = 12f
        count.setTextColor(Color.WHITE)
    }

    private fun configureTextAction(label: TextView, count: TextView, text: String) {
        label.text = text
        label.gravity = Gravity.CENTER
        label.textSize = 12f
        label.setTextColor(Color.WHITE)
        label.background = oval(0x66000000, context.dp(28).toFloat(), 0x44FFFFFF, context.dp(1))
        label.isClickable = true
        label.isFocusable = true
        count.gravity = Gravity.CENTER
        count.textSize = 12f
        count.setTextColor(Color.WHITE)
    }

    private fun commentsSheet(): LinearLayout {
        commentsPanel.orientation = LinearLayout.VERTICAL
        commentsPanel.background = rounded(0xF21B1E24.toInt(), context.dp(8).toFloat())
        commentsPanel.visibility = View.GONE
        commentsPanel.isClickable = true
        commentsPanel.isFocusable = false
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "评论"
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }
        closeComments.text = "关闭"
        closeComments.gravity = Gravity.CENTER
        closeComments.setTextColor(Color.WHITE)
        closeComments.background = rounded(0x33FFFFFF, context.dp(8).toFloat())
        header.addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(closeComments, LinearLayout.LayoutParams(context.dp(72), context.dp(44)))
        commentsPanel.addView(header)

        commentsList.orientation = LinearLayout.VERTICAL
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            setOnTouchListener { view, _ ->
                view.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
        }
        scroll.addView(commentsList)
        commentsPanel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val composer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        commentInput.hint = "写点评论..."
        commentInput.setHintTextColor(0x99FFFFFF.toInt())
        commentInput.setTextColor(Color.WHITE)
        commentInput.textSize = 15f
        commentInput.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_NORMAL or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        commentInput.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        commentInput.isSingleLine = false
        commentInput.minLines = 1
        commentInput.maxLines = 3
        commentInput.isFocusable = true
        commentInput.isFocusableInTouchMode = true
        commentInput.isCursorVisible = true
        commentInput.textLocale = Locale.SIMPLIFIED_CHINESE
        commentInput.setHorizontallyScrolling(false)
        commentInput.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        commentInput.background = rounded(0x22FFFFFF, context.dp(8).toFloat())
        commentInput.setPadding(context.dp(12), 0, context.dp(12), 0)
        commentInput.setOnFocusChangeListener { view, hasFocus ->
            if (hasFocus) view.parent?.requestDisallowInterceptTouchEvent(true)
        }
        commentInput.setOnTouchListener { view, _ ->
            view.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
        sendComment.text = "发送"
        sendComment.gravity = Gravity.CENTER
        sendComment.setTextColor(Color.BLACK)
        sendComment.setTypeface(null, Typeface.BOLD)
        sendComment.background = rounded(ACCENT, context.dp(8).toFloat())
        composer.addView(commentInput, LinearLayout.LayoutParams(0, context.dp(48), 1f))
        composer.addView(sendComment, LinearLayout.LayoutParams(context.dp(72), context.dp(48)).apply {
            marginStart = context.dp(8)
        })
        commentsPanel.addView(composer)
        return commentsPanel
    }

    private fun applyInsets(left: Int, top: Int, right: Int, bottom: Int, imeBottom: Int) {
        systemLeftInset = left
        systemTopInset = top
        systemRightInset = right
        systemBottomInset = bottom
        imeBottomInset = imeBottom
        updateChromeLayout()
        refreshCommentsPanelLayout()
    }

    private fun updateChromeLayout() {
        val viewWidth = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val viewHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val compact = viewHeight < context.dp(720) || viewWidth < context.dp(390)
        val veryShort = viewHeight < context.dp(640)
        val sideWidth = context.dp(if (compact) 68 else 76)
        val sideRight = systemRightInset + context.dp(if (compact) 8 else 14)
        val sideBottom = systemBottomInset + context.dp(
            when {
                veryShort -> 86
                compact -> 104
                else -> 112
            }
        )
        val horizontalGutter = context.dp(if (compact) 14 else 20)
        val bottomPadding = systemBottomInset + context.dp(if (compact) 72 else 86)
        val rightPadding = sideWidth + sideRight + context.dp(if (compact) 12 else 18)

        bottomOverlayView.setPadding(
            systemLeftInset + horizontalGutter,
            context.dp(if (compact) 14 else 20),
            rightPadding,
            bottomPadding
        )
        (sideActionsView.layoutParams as? LayoutParams)?.let { params ->
            params.width = sideWidth
            params.rightMargin = sideRight
            params.bottomMargin = sideBottom
            sideActionsView.layoutParams = params
        }
        (seekBar.layoutParams as? LayoutParams)?.let { params ->
            params.width = LayoutParams.MATCH_PARENT
            params.height = context.dp(44)
            params.gravity = Gravity.BOTTOM
            params.leftMargin = -context.dp(18)
            params.rightMargin = -context.dp(18)
            params.bottomMargin = systemBottomInset + context.dp(if (compact) 14 else 18)
            seekBar.layoutParams = params
        }
        (time.layoutParams as? LayoutParams)?.let { params ->
            params.gravity = Gravity.END or Gravity.BOTTOM
            params.rightMargin = systemRightInset + context.dp(if (compact) 16 else 22)
            params.bottomMargin = systemBottomInset + context.dp(if (compact) 58 else 64)
            time.layoutParams = params
        }

        title.textSize = if (compact) 17f else 19f
        author.textSize = if (compact) 13f else 14f
        badge.textSize = if (compact) 11f else 12f
        license.textSize = if (compact) 10f else 11f
        discovery.textSize = 10f
        discovery.visibility = if (veryShort) View.GONE else View.VISIBLE
        time.textSize = 12f
        updatePlayerFrame(viewWidth, viewHeight)
    }

    private fun updatePlayerFrame(viewWidth: Int, viewHeight: Int) {
        val availableWidth = (viewWidth - systemLeftInset - systemRightInset).coerceAtLeast(context.dp(240))
        val availableHeight = (viewHeight - systemTopInset - systemBottomInset).coerceAtLeast(context.dp(240))
        var playerWidth = availableWidth
        var playerHeight = (playerWidth * PLAYER_HEIGHT_RATIO / PLAYER_WIDTH_RATIO)
        if (playerHeight > availableHeight) {
            playerHeight = availableHeight
            playerWidth = (playerHeight * PLAYER_WIDTH_RATIO / PLAYER_HEIGHT_RATIO)
        }
        (playerView.layoutParams as? LayoutParams)?.let { params ->
            params.width = playerWidth
            params.height = playerHeight
            params.gravity = Gravity.CENTER
            params.leftMargin = systemLeftInset
            params.rightMargin = systemRightInset
            playerView.layoutParams = params
        }
    }

    private fun refreshCommentsPanelLayout() {
        val params = commentsPanel.layoutParams as? LayoutParams ?: return
        val viewHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val imeVisible = imeBottomInset > systemBottomInset
        val bottomInset = maxOf(imeBottomInset, systemBottomInset)
        val compact = viewHeight < context.dp(720)
        val availableHeight = (viewHeight - systemTopInset - bottomInset - context.dp(16))
            .coerceAtLeast(context.dp(260))
        params.height = if (imeVisible) {
            availableHeight.coerceIn(context.dp(260), context.dp(if (compact) 400 else 430))
        } else {
            (viewHeight * if (compact) 0.48f else 0.42f).toInt()
                .coerceIn(context.dp(300), context.dp(if (compact) 420 else 460))
        }
        params.leftMargin = systemLeftInset
        params.rightMargin = systemRightInset
        params.bottomMargin = if (imeVisible) imeBottomInset else systemBottomInset
        commentsPanel.setPadding(
            context.dp(if (compact) 16 else 20),
            context.dp(14),
            context.dp(if (compact) 16 else 20),
            context.dp(12) + if (imeVisible) 0 else systemBottomInset
        )
        commentsPanel.layoutParams = params
    }

    private fun commentRow(text: String): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, context.dp(10), 0, context.dp(10))
        }
    }

    private fun rounded(color: Int, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
        }
    }

    private fun oval(color: Int, radius: Float, strokeColor: Int, strokeWidth: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            cornerRadius = radius
            if (strokeWidth > 0) setStroke(strokeWidth, strokeColor)
        }
    }

    private companion object {
        const val ACCENT = 0xFF00D1A7.toInt()
        const val PRELOAD_ACCENT = 0x7F00D1A7
        const val LIKE = 0xFFFF3B5F.toInt()
        const val HEART_OUTLINE = "♡"
        const val HEART_FILLED = "♥"
        const val PLAYER_WIDTH_RATIO = 4
        const val PLAYER_HEIGHT_RATIO = 3
    }
}

private class CommentEditText(context: Context) : EditText(context) {
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        outAttrs.imeOptions = (outAttrs.imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or
            EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_NORMAL or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE
        return connection
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        return super.onTouchEvent(event)
    }
}
