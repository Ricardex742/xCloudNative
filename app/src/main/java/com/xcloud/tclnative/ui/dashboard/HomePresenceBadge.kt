package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.xcloud.tclnative.catalog.XboxFriend
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.UiTheme
import kotlin.math.roundToInt

/** A visual badge inside the card. The parent remains its sole focus and touch target. */
// The dashboard constructs this view with its own avatar loader.
@android.annotation.SuppressLint("ViewConstructor")
internal class HomePresenceBadge(context: Context, private val posters: PosterLoader) : LinearLayout(context) {
    private val images = mutableListOf<FixedArtworkView>()
    private var visibleFriends = emptyList<XboxFriend>()
    private var sizeScale = 0f
    private var compact = false
    private var theme: UiTheme? = null

    init {
        tag = "home-friends-playing"
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun bind(friends: List<XboxFriend>, scale: Float, compact: Boolean) {
        visibility = if (friends.isEmpty()) GONE else VISIBLE
        val palette = DashboardTheme.palette
        if (friends == visibleFriends && scale == sizeScale && this.compact == compact && theme == palette.theme) return
        images.forEach(posters::cancel)
        images.clear()
        removeAllViews()
        visibleFriends = friends
        sizeScale = scale
        this.compact = compact
        theme = palette.theme
        if (friends.isEmpty()) return

        fun px(value: Int) = (value * scale).roundToInt().coerceAtLeast(1)
        background = GradientDrawable().apply {
            cornerRadius = px(9).toFloat()
            setColor(palette[UiColor.PANEL_BOTTOM])
            setStroke(px(1), DashboardTheme.accent)
        }
        val padding = px(if (compact) 3 else 5)
        setPadding(padding, px(3), padding, px(3))
        val shown = friends.take(if (compact) 1 else 2)
        for (friend in shown) {
            val size = px(if (compact) 15 else 22)
            val initial = friend.gamertag.take(1)
            val initialsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = px(if (compact) 9 else 12).toFloat()
                color = Color.WHITE
                typeface = Typeface.DEFAULT_BOLD
            }
            val avatar = object : FrameLayout(context) {
                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    val baseline = (height - initialsPaint.ascent() - initialsPaint.descent()) / 2f
                    canvas.drawText(initial, width / 2f, baseline, initialsPaint)
                }
            }.apply {
                setWillNotDraw(false)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(palette[UiColor.AVATAR])
                }
                clipToOutline = true
            }
            val image = FixedArtworkView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = INVISIBLE
            }
            avatar.addView(image, FrameLayout.LayoutParams(size, size))
            images.add(image)
            if (friend.avatarUrl != null) posters.load(image, friend.avatarUrl, 96, 96) { ready ->
                if (ready) (image.drawable as? BitmapDrawable)?.let { picture ->
                    image.setImageDrawable(RoundedBitmapDrawableFactory.create(resources, picture.bitmap).apply {
                        isCircular = true
                    })
                }
                image.visibility = if (ready) VISIBLE else INVISIBLE
            }
            addView(avatar, LayoutParams(size, size).apply { marginEnd = px(2) })
        }
        if (friends.size > shown.size) addView(label("+${friends.size - shown.size}", px(13)))
        if (!compact) {
            addView(label(UiText.text("Jogando agora"), px(14)),
                LayoutParams(-2, -2).apply { marginStart = px(4) })
        }
    }

    private fun label(value: String, size: Int) = TextView(context).apply {
        text = value
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        typeface = DashboardTheme.font(context, true)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }
}
