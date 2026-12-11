package com.xcloud.tclnative.ui.dashboard

import android.annotation.SuppressLint

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import com.xcloud.tclnative.i18n.LocalizedTextView
import com.xcloud.tclnative.i18n.UiText
import kotlin.math.roundToInt

internal const val xboxCloudBackground = 0xff1b1d20.toInt()
private const val xboxCloudSurface = 0xff2f3238.toInt()
private const val xboxCloudHover = 0xff3e434b.toInt()

private fun Context.cloudDp(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

internal fun xboxCloudPlate(context: Context, color: Int, radius: Int): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadius = context.cloudDp(radius).toFloat() }

internal fun xboxCloudFocus(context: Context, base: Int, radius: Int, highlight: Int = xboxCloudHover): StateListDrawable =
    StateListDrawable().apply {
        fun active() = xboxCloudPlate(context, highlight, radius).apply {
            setStroke(context.cloudDp(2).coerceAtLeast(1), Color.WHITE)
        }
        addState(intArrayOf(android.R.attr.state_focused), active())
        addState(intArrayOf(android.R.attr.state_pressed), active())
        addState(intArrayOf(android.R.attr.state_selected), xboxCloudPlate(context, xboxCloudHover, radius))
        addState(intArrayOf(), xboxCloudPlate(context, base, radius))
    }

internal fun xboxCloudButton(
    context: Context, label: String, glyph: ConsoleGlyph? = null, vertical: Boolean = false,
    prominent: Boolean = true, action: () -> Unit
): TextView = LocalizedTextView(context).apply {
    id = View.generateViewId()
    text = label
    setTextColor(Color.WHITE)
    textSize = if (vertical) 11f else 14f
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    gravity = Gravity.CENTER
    isFocusable = true
    isFocusableInTouchMode = true
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    val padding = context.cloudDp(if (vertical) 3 else 12)
    setPadding(padding, padding, padding, padding)
    background = xboxCloudFocus(context, if (prominent) xboxCloudSurface else Color.TRANSPARENT, 8)
    glyph?.let {
        val icon = ConsoleIconDrawable(it, context.cloudDp(20), ColorStateList.valueOf(Color.WHITE))
        if (vertical) setCompoundDrawablesRelativeWithIntrinsicBounds(null, icon, null, null)
        else setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
        compoundDrawablePadding = context.cloudDp(if (vertical) 4 else 8)
    }
    setOnClickListener { action() }
}

internal data class XboxCloudShelf(val category: LibraryTab, val games: List<CatalogCard>)

/** Native dock for wide displays and the bottom navigation for narrow ones. */
@SuppressLint("ViewConstructor") // Programmatic view with required navigation callbacks.
internal class XboxCloudDock(
    context: Context, home: () -> Unit, library: () -> Unit, friends: () -> Unit, options: () -> Unit
) : LinearLayout(context) {
    val homeButton = xboxCloudButton(context, UiText.text("Início"), ConsoleGlyph.HOME, true, false, home)
    private val libraryButton = xboxCloudButton(context, UiText.text("Biblioteca"), ConsoleGlyph.LIBRARY, true, false, library)
    private val friendsButton = xboxCloudButton(context, UiText.text("Amigos"), ConsoleGlyph.ACCOUNT, true, false, friends)
    private val settingsButton = xboxCloudButton(context, UiText.text("Configurações"), ConsoleGlyph.SETTINGS, true, false, options).apply {
        contentDescription = text
    }
    private val brand = xboxCloudButton(context, "", ConsoleGlyph.XBOX, true, false, options).apply {
        contentDescription = "Xbox"
    }
    private val spacer = View(context)
    private var bottomBar: Boolean? = null

    init {
        gravity = Gravity.CENTER
        setBackgroundColor(0xff1a1b1e.toInt())
        listOf(brand, homeButton, libraryButton, friendsButton, spacer, settingsButton).forEach { addView(it) }
    }

    fun layoutFor(bottom: Boolean, isHome: Boolean, searchId: Int) {
        selected(isHome)
        if (bottomBar != bottom) {
            bottomBar = bottom
            orientation = if (bottom) HORIZONTAL else VERTICAL
            brand.visibility = if (bottom) GONE else VISIBLE
            spacer.visibility = if (bottom) GONE else VISIBLE
            settingsButton.text = if (bottom) UiText.text("Configurações") else ""
            spacer.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            for (button in listOf(brand, homeButton, libraryButton, friendsButton, settingsButton)) {
                button.layoutParams = if (bottom) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                    else LayoutParams(LayoutParams.MATCH_PARENT, context.cloudDp(54))
            }
        }
        for (button in listOf(brand, homeButton, libraryButton, friendsButton, settingsButton)) {
            button.nextFocusRightId = if (bottom) View.NO_ID else searchId
            button.nextFocusUpId = if (bottom) searchId else View.NO_ID
        }
    }

    fun selected(isHome: Boolean) {
        homeButton.isSelected = isHome
        libraryButton.isSelected = !isHome
    }
}

/** The shelves have bounded cards and only request artwork visible in both scroll directions. */
@SuppressLint("ViewConstructor") // Programmatic view with the dashboard's catalog and artwork callbacks.
internal class XboxCloudHome(
    context: Context,
    private val posters: PosterLoader,
    private val onSelect: (CatalogCard) -> Unit,
    private val onDetails: (CatalogCard) -> Unit,
    private val onPlay: (CatalogCard) -> Unit,
    private val onBrowse: (LibraryTab) -> Unit
) : ScrollView(context) {
    private data class Art(val view: ImageView, val url: String?, val size: ArtworkSize, var loaded: Boolean = false)
    private val artwork = mutableListOf<Art>()
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var currentShelves: List<XboxCloudShelf>? = null
    private var currentFeatured: CatalogCard? = null
    private lateinit var firstAction: View
    private val visibleRect = Rect()
    private val contentRect = Rect()

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        submit(null, emptyList())
    }

    fun submit(featured: CatalogCard?, shelves: List<XboxCloudShelf>) {
        if (currentFeatured == featured && currentShelves == shelves) {
            refreshArtwork()
            return
        }
        currentFeatured = featured
        currentShelves = shelves
        val restore = findFocus()?.tag
        val restoreScroll = scrollY
        releaseArtwork()
        artwork.clear()
        content.removeAllViews()
        val hero = addHero(featured)
        var focusToRestore: View? = hero.takeIf { restore == it.tag }
        shelves.filter { it.games.isNotEmpty() }.forEach { shelf ->
            val match = addShelf(shelf, restore)
            if (match != null) focusToRestore = match
        }
        val bottom = View(context)
        content.addView(bottom, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, context.cloudDp(12)))
        if (restoreScroll > 0 || focusToRestore != null) post {
            if (currentShelves === shelves && isShown) {
                scrollTo(0, restoreScroll)
                focusToRestore?.requestFocus()
            }
        }
    }

    private fun label(text: String, size: Float, bold: Boolean): TextView = LocalizedTextView(context).apply {
        this.text = text
        textSize = size
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        setTextColor(Color.WHITE)
    }

    private fun addHero(featured: CatalogCard?): View {
        val dp = context::cloudDp
        val height = if (resources.configuration.smallestScreenWidthDp >= 600) 320 else 210
        val hero = FrameLayout(context).apply {
            background = xboxCloudPlate(context, 0xff24272c.toInt(), 12)
            clipToOutline = true
        }
        content.addView(hero, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(height)).apply {
            bottomMargin = dp(18)
        })
        val heroUrl = featured?.product?.heroUrl ?: featured?.game?.heroUrl ?: featured?.tileUrl
        if (heroUrl != null) {
            addArt(hero, heroUrl, ArtworkSize(1024, 512))
            val shade = View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(0xf21b1d20.toInt(), 0x861b1d20.toInt(), 0x001b1d20))
            }
            hero.addView(shade, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        val caption = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(dp(22), 0, dp(12), dp(16))
        }
        hero.addView(caption, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.BOTTOM))
        if (featured != null) caption.addView(label("Xbox Cloud Gaming", 14f, true))
        caption.addView(label(featured?.name ?: "Xbox Cloud Gaming", if (height > 210) 38f else 28f, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(9) })
        val canPlay = featured?.playableGame() != null
        firstAction = xboxCloudButton(context,
            if (canPlay) UiText.text("Jogar na nuvem") else UiText.text("Biblioteca"),
            if (canPlay) ConsoleGlyph.CLOUD else ConsoleGlyph.LIBRARY) {
            if (featured != null && canPlay) onPlay(featured) else onBrowse(LibraryTab.ALL)
        }.apply {
            tag = "xbox-cloud-hero"
            if (canPlay) background = xboxCloudFocus(context, 0xff007738.toInt(), 8, 0xff008746.toInt())
            if (featured != null) setOnFocusChangeListener { _, focused -> if (focused) onSelect(featured) }
        }
        caption.addView(firstAction, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)))
        return firstAction
    }

    private fun addShelf(shelf: XboxCloudShelf, restore: Any?): View? {
        val dp = context::cloudDp
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(shelf.category.label, 21f, true).apply {
            text = text.toString().lowercase(UiText.locale).replaceFirstChar { it.titlecase(UiText.locale) }
            maxLines = 2
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val open = xboxCloudButton(context, UiText.text("Ver tudo"), prominent = false) { onBrowse(shelf.category) }
        open.contentDescription = UiText.text("Ver tudo") + " · " + shelf.category.label
        header.addView(open, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)))
        content.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val covers = LinearLayout(context)
        val row = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(covers)
            setOnScrollChangeListener { _, _, _, _, _ -> refreshArtwork() }
        }
        content.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        })
        var restoreView: View? = null
        for (card in shelf.games) {
            val tile = FrameLayout(context).apply {
                id = View.generateViewId()
                tag = shelf.category to card.key
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                contentDescription = card.name
                background = xboxCloudPlate(context, xboxCloudSurface, 8)
                clipToOutline = true
                setOnClickListener { onSelect(card); onDetails(card) }
                setOnFocusChangeListener { _, focused -> if (focused) onSelect(card) }
            }
            val focus = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(2).coerceAtLeast(1), Color.WHITE)
            }
            tile.foreground = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), focus)
                addState(intArrayOf(), xboxCloudPlate(context, Color.TRANSPARENT, 8))
            }
            addArt(tile, card.posterUrl ?: card.tileUrl, ArtworkSize(240, 360))
            val title = label(card.name, 13f, true).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), dp(7), dp(8), dp(7))
                setBackgroundColor(0xd91b1d20.toInt())
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            tile.addView(title, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            covers.addView(tile, LinearLayout.LayoutParams(dp(136), dp(204)).apply { marginEnd = dp(10) })
            if (tile.tag == restore) restoreView = tile
        }
        return restoreView
    }

    private fun addArt(parent: FrameLayout, url: String?, size: ArtworkSize) {
        if (url == null) return
        val image = FixedArtworkView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        parent.addView(image, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        artwork.add(Art(image, url, size))
    }

    fun focusContent() { firstAction.requestFocus() }

    fun releaseArtwork() {
        for (art in artwork) if (art.loaded) {
            posters.cancel(art.view)
            art.loaded = false
        }
    }

    fun refreshArtwork() {
        if (!isShown || !getGlobalVisibleRect(contentRect)) return
        for (art in artwork) {
            val visible = art.view.getGlobalVisibleRect(visibleRect) && Rect.intersects(visibleRect, contentRect)
            if (visible == art.loaded) continue
            art.loaded = visible
            if (visible) posters.load(art.view, art.url, art.size.width, art.size.height)
            else posters.cancel(art.view)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b); refreshArtwork()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt); refreshArtwork()
    }
}
