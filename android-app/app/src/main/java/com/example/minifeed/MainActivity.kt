package com.example.minifeed

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.example.minifeed.data.CatalogRepository
import com.example.minifeed.data.LocalSocialStore
import com.example.minifeed.discovery.ResourceDiscoveryService
import com.example.minifeed.feed.VideoFeedAdapter
import com.example.minifeed.media.Media3CacheManager
import com.example.minifeed.metrics.MetricsReporter
import com.example.minifeed.playback.PlayerSlotCoordinator
import com.example.minifeed.util.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class MainActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val metrics = MetricsReporter()
    private lateinit var root: FrameLayout
    private lateinit var loadingView: View
    private lateinit var recyclerView: RecyclerView
    private lateinit var coordinator: PlayerSlotCoordinator
    private lateinit var cacheManager: Media3CacheManager
    private var adapterReady = false
    private var foregroundOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.BLACK
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        )
        metrics.init(this)
        cacheManager = Media3CacheManager(this)
        showLoading()
        activityScope.launch {
            bootFeed()
        }
    }

    override fun onResume() {
        super.onResume()
        if (adapterReady && foregroundOnce) {
            coordinator.onForegrounded()
        }
        foregroundOnce = true
    }

    override fun onPause() {
        if (adapterReady) coordinator.onBackgrounded()
        super.onPause()
    }

    override fun onDestroy() {
        if (adapterReady) coordinator.release()
        cacheManager.release()
        activityScope.cancel()
        super.onDestroy()
    }

    private suspend fun bootFeed() {
        val repository = CatalogRepository(this)
        val discoveryService = ResourceDiscoveryService(repository)
        val report = withContext(Dispatchers.IO) {
            discoveryService.discover()
        }
        metrics.discovery(
            "verified=${report.verifiedCount} rejected=${report.rejectedCount} resources=${report.resources.size}"
        )
        report.notes.take(5).forEach { metrics.discovery("probe rejected $it") }
        val feedItems = repository.buildFeed(report.resources)
        if (feedItems.isEmpty()) {
            showFatal("No playable resources were found. Add HTTPS MP4/HLS URLs to bootstrap_catalog.json.")
            return
        }
        val summary = "Resources ${report.verifiedCount}/${report.resources.size} verified"
        coordinator = PlayerSlotCoordinator(
            context = this,
            feedItems = feedItems,
            cacheManager = cacheManager,
            metrics = metrics,
            discoverySummary = summary
        )
        showFeed(feedItems)
    }

    private fun showLoading() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        val column = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), 0, dp(28), 0)
        }
        val spinner = ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(0xFF00D1A7.toInt())
        }
        val title = TextView(this).apply {
            text = "Finding playable video resources"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(8))
        }
        val body = TextView(this).apply {
            text = "Probing trusted MP4 and HLS catalog entries"
            setTextColor(0xB8FFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
        }
        column.addView(spinner, android.widget.LinearLayout.LayoutParams(dp(52), dp(52)))
        column.addView(title)
        column.addView(body)
        root.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        loadingView = column
        setContentView(root)
    }

    private fun showFeed(feedItems: List<com.example.minifeed.data.FeedItem>) {
        ViewCompat.setOnApplyWindowInsetsListener(root, null)
        root.setPadding(0, 0, 0, 0)
        val snapHelper = PagerSnapHelper()
        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity, RecyclerView.VERTICAL, false)
            itemAnimator = null
            setHasFixedSize(true)
            setItemViewCacheSize(FEED_VIEW_CACHE_SIZE)
            overScrollMode = RecyclerView.OVER_SCROLL_NEVER
        }
        val socialStore = LocalSocialStore(this)
        val feedAdapter = VideoFeedAdapter(
            items = feedItems,
            coordinator = coordinator,
            socialStore = socialStore,
            scope = activityScope,
            onSwipePage = { currentPosition, direction ->
                handlePageSwipe(currentPosition, direction, snapHelper, feedItems.size)
            }
        )
        recyclerView.adapter = feedAdapter
        snapHelper.attachToRecyclerView(recyclerView)
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    selectSnappedPage(snapHelper, reason = "scroll-idle")
                }
            }
        })
        root.removeAllViews()
        root.addView(recyclerView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        adapterReady = true
        recyclerView.post {
            selectPage(0, reason = "initial")
        }
    }

    private fun selectSnappedPage(snapHelper: PagerSnapHelper, reason: String) {
        val snapView = snapHelper.findSnapView(recyclerView.layoutManager) ?: return
        val index = recyclerView.layoutManager?.getPosition(snapView) ?: return
        selectPage(index, reason)
    }

    private fun selectPage(index: Int, reason: String) {
        if (index == RecyclerView.NO_POSITION || index < 0) return
        val holder = recyclerView.findViewHolderForAdapterPosition(index) as? VideoFeedAdapter.VideoViewHolder
        if (holder == null) {
            recyclerView.postDelayed({ selectPage(index, "$reason-wait-holder") }, 80L)
            return
        }
        coordinator.attachPage(holder.handle(index))
        coordinator.selectPage(index, reason)
        Log.d("MiniFeedPlayback", "select index=$index reason=$reason")
    }

    private fun handlePageSwipe(currentPosition: Int, direction: Int, snapHelper: PagerSnapHelper, itemCount: Int) {
        if (currentPosition == RecyclerView.NO_POSITION) return
        val targetIndex = (currentPosition + direction).coerceIn(0, itemCount - 1)
        if (targetIndex == currentPosition) return
        recyclerView.stopScroll()
        (recyclerView.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(targetIndex, 0)
            ?: recyclerView.scrollToPosition(targetIndex)
        recyclerView.post { selectPage(targetIndex, reason = "gesture-swipe") }
        recyclerView.postDelayed({ selectSnappedPage(snapHelper, reason = "gesture-settle") }, 250L)
    }

    private fun showFatal(message: String) {
        root.removeAllViews()
        root.addView(TextView(this).apply {
            text = message
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(28), 0, dp(28), 0)
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private companion object {
        const val FEED_VIEW_CACHE_SIZE = 5
    }
}
