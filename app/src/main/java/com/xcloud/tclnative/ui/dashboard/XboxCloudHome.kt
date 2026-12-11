package com.xcloud.tclnative.ui.dashboard

import android.annotation.SuppressLint

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.xcloud.tclnative.catalog.CatalogCard
import com.xcloud.tclnative.catalog.LibraryTab
import com.xcloud.tclnative.catalog.XboxCampaign
import com.xcloud.tclnative.catalog.XboxFriend
import com.xcloud.tclnative.i18n.LocalizedTextView
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.XboxCloudPreferences
import kotlin.math.roundToInt

internal const val xboxCloudBackground = 0xff1b1d20.toInt()
internal const val xboxCloudShell = 0xff08090a.toInt()
private const val xboxCloudSurface = 0xff202124.toInt()
private const val xboxCloudHover = 0xff303235.toInt()

internal fun Context.cloudDp(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

internal fun xboxCloudPlate(context: Context, color: Int, radius: Int): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadius = context.cloudDp(radius).toFloat() }

internal fun xboxCloudFocus(context: Context, base: Int, radius: Int, highlight: Int = xboxCloudHover,
                            selected: Int = xboxCloudSurface): StateListDrawable =
    StateListDrawable().apply {
        val contrast = XboxCloudPreferences(context).highContrast
        fun active() = xboxCloudPlate(context, highlight, radius).apply {
            setStroke(context.cloudDp(if (contrast) 3 else 2).coerceAtLeast(1), if (contrast) Color.YELLOW else Color.WHITE)
        }
        addState(intArrayOf(android.R.attr.state_focused), active())
        addState(intArrayOf(android.R.attr.state_pressed), active())
        addState(intArrayOf(android.R.attr.state_selected), xboxCloudPlate(context, selected, radius))
        addState(intArrayOf(), xboxCloudPlate(context, base, radius))
    }

internal fun xboxCloudButton(
    context: Context, label: String, glyph: ConsoleGlyph? = null,
    prominent: Boolean = true, iconSize: Int = 18, action: () -> Unit
): TextView = LocalizedTextView(context).apply {
    id = View.generateViewId()
    text = label
    setTextColor(Color.WHITE)
    textSize = 14f
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    includeFontPadding = false
    gravity = Gravity.CENTER
    isFocusable = true
    isFocusableInTouchMode = true
    isSoundEffectsEnabled = XboxCloudPreferences(context).navigationSounds
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    val padding = context.cloudDp(if (label.isEmpty()) 3 else 12)
    setPadding(padding, 0, padding, 0)
    background = xboxCloudFocus(context, if (prominent) xboxCloudSurface else Color.TRANSPARENT, 8)
    glyph?.let { setXboxCloudIcon(it, iconSize) }
    setOnClickListener { action() }
}

internal fun TextView.setXboxCloudIcon(glyph: ConsoleGlyph, size: Int) {
    val edge = context.cloudDp(size)
    val icon = ConsoleIconDrawable(glyph, edge, ColorStateList.valueOf(Color.WHITE))
    if (text.isEmpty()) {
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null)
        foreground = LayerDrawable(arrayOf(icon)).apply {
            setLayerSize(0, edge, edge)
            setLayerGravity(0, Gravity.CENTER)
        }
    } else {
        foreground = null
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
        compoundDrawablePadding = context.cloudDp(8)
    }
}

internal enum class XboxCloudShelfStyle { SQUARE, CAROUSEL, FRIENDS, PORTRAIT }

internal data class XboxCloudShelf(
    val title: String?,
    val category: LibraryTab?,
    val games: List<CatalogCard>,
    val style: XboxCloudShelfStyle = XboxCloudShelfStyle.PORTRAIT,
    val friends: Map<String, XboxFriend> = emptyMap(),
    val campaigns: Map<String, XboxCampaign> = emptyMap()
)

internal class XboxCloudDashboardBackground(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rebuild(w, h)
    }

    fun refreshPresentation() { rebuild(width, height); invalidate() }

    private fun rebuild(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (XboxCloudPreferences(context).highContrast) {
            paint.shader = null
            paint.color = Color.BLACK
            return
        }
        paint.shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xff39473b.toInt(), 0xff202823.toInt(),
            xboxCloudShell), floatArrayOf(0f, .44f, 1f), Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(w * .5f, minOf(w * .42f, context.cloudDp(410).toFloat()))
                postTranslate(w * .5f, 0f)
            })
        }
    }

    override fun onDraw(canvas: Canvas) { canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint) }
}

@SuppressLint("ViewConstructor")
internal class XboxCloudDock(
    context: Context, home: () -> Unit, library: () -> Unit, search: () -> Unit, friends: () -> Unit
) : LinearLayout(context) {
    val homeButton = xboxCloudButton(context, "", ConsoleGlyph.CLOUD_HOME, prominent = false, iconSize = 22, action = home)
        .apply { contentDescription = UiText.text("Início") }
    val libraryButton = xboxCloudButton(context, "", ConsoleGlyph.LIBRARY, prominent = false, iconSize = 22, action = library)
        .apply { contentDescription = UiText.text("Biblioteca") }
    val searchButton = xboxCloudButton(context, "", ConsoleGlyph.SEARCH, prominent = false, iconSize = 22, action = search)
        .apply { contentDescription = UiText.text("Pesquisar jogos") }
    private val friendsButton = xboxCloudButton(context, "", ConsoleGlyph.ACCOUNT, prominent = false, iconSize = 22, action = friends)
        .apply { contentDescription = UiText.text("Amigos") }
    private var rail: Boolean? = null
    private var wasHome: Boolean? = null
    private var wasLibrary: Boolean? = null

    init {
        for (item in listOf(homeButton, libraryButton, searchButton, friendsButton)) {
            item.background = xboxCloudFocus(context, Color.TRANSPARENT, 20, selected = Color.TRANSPARENT)
            addView(item, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
    }

    fun setRail(enabled: Boolean) {
        if (rail == enabled) return
        rail = enabled
        orientation = if (enabled) VERTICAL else HORIZONTAL
        background = if (enabled) xboxCloudPlate(context, 0xff151618.toInt(), 12) else null
        val padding = if (enabled) context.cloudDp(5) else 0
        setPadding(padding, padding, padding, padding)
        searchButton.visibility = if (enabled) GONE else VISIBLE
        friendsButton.visibility = if (enabled) VISIBLE else GONE
        for (item in listOf(homeButton, libraryButton, searchButton, friendsButton)) {
            item.layoutParams = if (enabled) LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
                else LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }
    }

    fun select(home: Boolean, searching: Boolean, library: Boolean) {
        homeButton.isSelected = home
        libraryButton.isSelected = library
        searchButton.isSelected = searching
        if (wasHome != home) {
            wasHome = home
            homeButton.setXboxCloudIcon(if (home) ConsoleGlyph.CLOUD_HOME else ConsoleGlyph.HOME, 22)
        }
        if (wasLibrary != library) {
            wasLibrary = library
            libraryButton.setXboxCloudIcon(if (library) ConsoleGlyph.CLOUD_LIBRARY else ConsoleGlyph.LIBRARY, 22)
        }
    }
}

internal fun xboxCloudLabel(context: Context, text: CharSequence, size: Float, bold: Boolean = false): TextView =
    LocalizedTextView(context).apply {
        this.text = text
        textSize = size
        includeFontPadding = false
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        setTextColor(Color.WHITE)
    }

/** Requests artwork only while the corresponding tiles are visible in both scroll directions. */
@SuppressLint("ViewConstructor")
internal class XboxCloudHome(
    context: Context,
    private val posters: PosterLoader,
    private val onSelect: (CatalogCard) -> Unit,
    private val onDetails: (CatalogCard) -> Unit,
    private val onBrowse: (LibraryTab) -> Unit,
    private val onCampaign: (XboxCampaign) -> Unit = {}
) : ScrollView(context) {
    private data class Art(val view: ImageView, val url: String, val size: ArtworkSize, val placeholder: View?, var loaded: Boolean = false)
    private data class Row(val covers: LinearLayout, val style: XboxCloudShelfStyle)
    private data class TileKey(val style: XboxCloudShelfStyle, val category: LibraryTab?, val key: String)
    private val artwork = mutableListOf<Art>()
    private val rows = mutableListOf<Row>()
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var shelves: List<XboxCloudShelf>? = null
    private val visibleRect = Rect()
    private val contentRect = Rect()
    private var viewportWidth = 0
    private var firstCard: View? = null

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun setTopInset(inset: Int) {
        if (content.paddingTop != inset) content.setPadding(0, inset, 0, 0)
    }

    fun submit(next: List<XboxCloudShelf>) {
        if (shelves == next) { refreshArtwork(); return }
        val restoreTag = findFocus()?.tag
        val restoreScroll = scrollY
        shelves = next
        releaseArtwork()
        artwork.clear()
        rows.clear()
        content.removeAllViews()
        firstCard = null
        var focus: View? = null
        for (shelf in next) if (shelf.games.isNotEmpty()) {
            addShelf(shelf, restoreTag)?.let { focus = it }
        }
        resizeRows()
        if (restoreScroll > 0 || focus != null) post {
            if (shelves === next && isShown) { scrollTo(0, restoreScroll); focus?.requestFocus() }
        }
    }

    private fun addShelf(shelf: XboxCloudShelf, restoreTag: Any?): View? {
        val dp = context::cloudDp
        val carousel = shelf.style == XboxCloudShelfStyle.CAROUSEL
        shelf.title?.let { title ->
            val heading = xboxCloudLabel(context, title, 20f, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                val category = shelf.category?.takeUnless { shelf.style == XboxCloudShelfStyle.SQUARE }
                if (category != null) {
                    val chevron = ConsoleIconDrawable(ConsoleGlyph.CHEVRON_RIGHT, dp(16), textColors)
                    setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, chevron, null)
                    compoundDrawablePadding = dp(5)
                    background = xboxCloudFocus(context, Color.TRANSPARENT, 8)
                    isFocusable = true
                    setOnClickListener { onBrowse(category) }
                }
            }
            content.addView(heading, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)).apply {
                marginStart = dp(24)
                bottomMargin = dp(5)
            })
        }
        val covers = LinearLayout(context).apply { setPaddingRelative(dp(24), 0, dp(24), 0) }
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(covers)
        }
        content.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = if (carousel) dp(6) else 0
            bottomMargin = if (carousel) dp(12) else dp(26)
        })
        rows.add(Row(covers, shelf.style))
        var restore: View? = null
        for ((index, card) in shelf.games.withIndex()) {
            val tile = makeCard(card, shelf)
            firstCard = firstCard ?: tile
            if (tile.tag == restoreTag) restore = tile
            covers.addView(tile, LinearLayout.LayoutParams(dp(136), dp(136)).apply {
                marginEnd = if (index == shelf.games.lastIndex) 0 else dp(16)
            })
        }
        val indicators = if (carousel && shelf.games.size > 1) indicators(scroll, covers, shelf.games.size) else null
        if (indicators != null) content.addView(indicators, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply { bottomMargin = dp(9) })
        scroll.setOnScrollChangeListener { _, x, _, _, _ ->
            refreshArtwork()
            if (indicators != null) {
                val limit = (covers.width - scroll.width).coerceAtLeast(1)
                val active = (x.toFloat() / limit * (indicators.childCount - 1)).roundToInt()
                for (i in 0 until indicators.childCount) indicators.getChildAt(i).isSelected = i == active
            }
        }
        return restore
    }

    private fun indicators(scroll: HorizontalScrollView, covers: LinearLayout, count: Int) =
        LinearLayout(context).apply {
            gravity = Gravity.CENTER
            val dp = context::cloudDp
            for (i in 0 until count) addView(View(context).apply {
                fun dot(active: Boolean) = LayerDrawable(arrayOf(xboxCloudPlate(context,
                    if (active) Color.WHITE else 0xff838383.toInt(), 6))).apply {
                    setLayerSize(0, dp(if (active) 14 else 7), dp(7))
                    setLayerGravity(0, Gravity.CENTER)
                }
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_selected), dot(true))
                    addState(intArrayOf(), dot(false))
                }
                isSelected = i == 0
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnClickListener { scroll.smoothScrollTo((covers.width - scroll.width).coerceAtLeast(0) * i / (count - 1), 0) }
                isFocusable = false
            }, LinearLayout.LayoutParams(dp(18), LayoutParams.MATCH_PARENT))
        }

    private fun makeCard(card: CatalogCard, shelf: XboxCloudShelf): View {
        val dp = context::cloudDp
        val wide = shelf.style == XboxCloudShelfStyle.CAROUSEL
        val square = shelf.style == XboxCloudShelfStyle.SQUARE || shelf.style == XboxCloudShelfStyle.FRIENDS
        val friend = shelf.friends[card.key]
        val campaign = shelf.campaigns[card.key]
        val preferences = XboxCloudPreferences(context)
        val art = FrameLayout(context)
        val tile = FrameLayout(context).apply {
            id = View.generateViewId()
            tag = TileKey(shelf.style, shelf.category, card.key)
            contentDescription = listOfNotNull(card.name, campaign?.subtitle, friend?.gamertag).joinToString(" · ")
            background = xboxCloudPlate(context, xboxCloudSurface, 10)
            clipToOutline = true
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            isSoundEffectsEnabled = preferences.navigationSounds
            foreground = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), xboxCloudPlate(context, Color.TRANSPARENT, 10).apply {
                    val high = preferences.highContrast
                    setStroke(dp(if (high) 3 else 2).coerceAtLeast(1), if (high) Color.YELLOW else Color.WHITE)
                })
                addState(intArrayOf(), xboxCloudPlate(context, Color.TRANSPARENT, 10))
            }
            setOnClickListener {
                if (campaign != null) onCampaign(campaign) else {
                    onSelect(card)
                    onDetails(card)
                }
            }
            setOnFocusChangeListener { _, focused -> if (focused && campaign == null) onSelect(card) }
            addView(art, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                if (friend == null) LayoutParams.MATCH_PARENT else dp(136)))
        }
        val url = when {
            wide -> card.product?.heroUrl ?: card.game?.heroUrl ?: card.tileUrl ?: card.posterUrl
            square -> card.tileUrl ?: card.posterUrl
            else -> card.posterUrl ?: card.tileUrl
        }
        val placeholder = if (!wide && friend == null) xboxCloudLabel(context, card.name, 14f, true).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(8), 0)
            gravity = Gravity.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }.also { art.addView(it, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) } else null
        if (url != null) addArt(art, url, when {
            wide -> ArtworkSize(576, 324)
            square -> ArtworkSize(320, 320)
            else -> ArtworkSize(240, 360)
        }, placeholder)
        if (wide || card.gamePass) art.addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, 0x1a000000, 0xd7000000.toInt()))
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (card.gamePass && friend == null) art.addView(xboxCloudLabel(context, "GAME\nPASS", 7f, bold = true).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = xboxCloudPlate(context, Color.WHITE, 2)
            setPadding(dp(2), 0, dp(2), 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(14), Gravity.BOTTOM or Gravity.START).apply {
            marginStart = dp(8); bottomMargin = dp(if (wide) 48 else 8)
        })
        if (friend != null) {
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(7), dp(12), dp(9))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            panel.addView(xboxCloudLabel(context, card.name, 14f, true).apply { singleLine() })
            panel.addView(xboxCloudLabel(context, friend.gamertag, 14f).apply { singleLine(); setTextColor(0xffaaa9ab.toInt()) })
            friend.avatarUrl?.let { avatarUrl ->
                val avatar = FrameLayout(context).apply {
                    background = xboxCloudPlate(context, xboxCloudHover, 100)
                    clipToOutline = true
                }
                addArt(avatar, avatarUrl, ArtworkSize(48, 48))
                panel.addView(avatar, LinearLayout.LayoutParams(dp(24), dp(24)).apply { topMargin = dp(10) })
            }
            tile.addView(panel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(92), Gravity.BOTTOM))
        } else if (wide) {
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(15), 0, dp(15), dp(17))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(xboxCloudLabel(context, card.name, 20f, true).apply { singleLine() })
                campaign?.subtitle?.let { subtitle ->
                    addView(xboxCloudLabel(context, subtitle, 14f).apply {
                        singleLine()
                        setTextColor(0xffcfcdcd.toInt())
                    })
                }
            }
            art.addView(labels, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        return tile
    }

    private fun TextView.singleLine() { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }

    private fun addArt(parent: FrameLayout, url: String, size: ArtworkSize, placeholder: View? = null) {
        val image = FixedArtworkView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        parent.addView(image, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        artwork.add(Art(image, url, size, placeholder))
    }

    private fun resizeRows() {
        if (viewportWidth <= 0) return
        val dp = context::cloudDp
        val count = if (viewportWidth >= dp(640)) 4 else if (viewportWidth >= dp(440)) 3 else 2
        val base = ((viewportWidth - dp(48 + (count - 1) * 16)) / count).coerceAtLeast(dp(72))
        for ((covers, style) in rows) {
            val tileWidth = if (style == XboxCloudShelfStyle.CAROUSEL) minOf(2 * base + dp(16),
                (viewportWidth - dp(48)).coerceAtLeast(dp(72))) else base
            val tileHeight = when (style) {
                XboxCloudShelfStyle.CAROUSEL -> (tileWidth * .5625f).roundToInt()
                XboxCloudShelfStyle.PORTRAIT -> (tileWidth * 1.5f).roundToInt()
                XboxCloudShelfStyle.FRIENDS -> base + dp(92)
                XboxCloudShelfStyle.SQUARE -> base
            }
            for (index in 0 until covers.childCount) {
                val tile = covers.getChildAt(index) as FrameLayout
                tile.layoutParams.width = tileWidth
                tile.layoutParams.height = tileHeight
                if (style == XboxCloudShelfStyle.FRIENDS) tile.getChildAt(0).layoutParams.height = base
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val newWidth = MeasureSpec.getSize(widthMeasureSpec)
        if (viewportWidth != newWidth) {
            viewportWidth = newWidth
            resizeRows()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun focusContent(key: String? = null) {
        if (key != null) for ((covers, _) in rows) {
            for (i in 0 until covers.childCount) {
                val tile = covers.getChildAt(i)
                if ((tile.tag as? TileKey)?.key == key) {
                    tile.requestFocus()
                    return
                }
            }
        }
        firstCard?.requestFocus()
    }

    fun releaseArtwork() {
        for (art in artwork) if (art.loaded) {
            posters.cancel(art.view)
            art.placeholder?.visibility = VISIBLE
            art.loaded = false
        }
    }

    fun refreshArtwork() {
        if (!isShown || !getGlobalVisibleRect(contentRect)) return
        for (art in artwork) {
            val visible = art.view.getGlobalVisibleRect(visibleRect) && Rect.intersects(visibleRect, contentRect)
            if (visible == art.loaded) continue
            art.loaded = visible
            if (visible) posters.load(art.view, art.url, art.size.width, art.size.height) { ready ->
                art.placeholder?.visibility = if (ready) GONE else VISIBLE
            } else {
                posters.cancel(art.view)
                art.placeholder?.visibility = VISIBLE
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        refreshArtwork()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        refreshArtwork()
    }
}
