package com.xcloud.tclnative.ui.dashboard

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.GameShortcutId
import com.xcloud.tclnative.settings.GameShortcutSettings

// The ordering list is created in code with its dialog and preference store.
@SuppressLint("ViewConstructor")
internal class GameMenuOrderList(
    private val panel: ConsoleDialog,
    private val settings: GameShortcutSettings,
    private val available: List<GameShortcutId>
) : RecyclerView(panel.context) {
    private val order = settings.menuOrder(available).toMutableList()
    private data class Pick(val id: GameShortcutId, val original: List<GameShortcutId>)
    private var controllerPick: Pick? = null
    private var orderBeforeDrag: List<GameShortcutId>? = null

    private val dragHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        override fun onMove(list: RecyclerView, from: ViewHolder, to: ViewHolder): Boolean =
            move(from.bindingAdapterPosition, to.bindingAdapterPosition)

        override fun onSwiped(holder: ViewHolder, direction: Int) = Unit

        override fun isLongPressDragEnabled() = controllerPick == null

        override fun onSelectedChanged(holder: ViewHolder?, actionState: Int) {
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) orderBeforeDrag = order.toList()
            super.onSelectedChanged(holder, actionState)
        }
    })

    init {
        layoutManager = LinearLayoutManager(context)
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        isFocusable = true
        isVerticalScrollBarEnabled = true
        itemAnimator = DefaultItemAnimator().apply { supportsChangeAnimations = false }
        adapter = Rows()
        dragHelper.attachToRecyclerView(this)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        controllerPick?.let { pick ->
            (findViewHolderForItemId(pick.id.ordinal.toLong()) as? Row)?.label?.requestFocus()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val original = orderBeforeDrag
        val handled = super.dispatchTouchEvent(event)
        if (original != null) when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                orderBeforeDrag = null
                saveIfChanged(original)
            }
            MotionEvent.ACTION_CANCEL -> {
                orderBeforeDrag = null
                restore(original)
            }
        }
        return handled
    }

    fun handleKey(event: KeyEvent): Boolean {
        val held = controllerPick?.id ?: return false
        val key = event.keyCode
        when (key) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val from = order.indexOf(held)
                    val to = from + if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                    if (move(from, to)) scrollToPosition(to)
                }
            }
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    finishPick(commit = key != KeyEvent.KEYCODE_BUTTON_B && key != KeyEvent.KEYCODE_BACK &&
                        key != KeyEvent.KEYCODE_ESCAPE)
                }
            }
            else -> return false
        }
        return true
    }

    private fun move(from: Int, to: Int): Boolean {
        if (from !in order.indices || to !in order.indices || from == to) return false
        order.add(to, order.removeAt(from))
        adapter?.notifyItemMoved(from, to)
        return true
    }

    @SuppressLint("NotifyDataSetChanged") // Cancel restores a list of at most one row per shortcut.
    private fun restore(original: List<GameShortcutId>) {
        if (order == original) return
        order.clear()
        order.addAll(original)
        adapter?.notifyDataSetChanged()
    }

    private fun saveIfChanged(original: List<GameShortcutId>) {
        if (order != original) settings.saveMenuOrder(available, order)
    }

    private fun togglePick(id: GameShortcutId) {
        if (controllerPick?.id == id) {
            finishPick(commit = true)
        } else {
            finishPick(commit = false)
            controllerPick = Pick(id, order.toList())
            adapter?.notifyItemChanged(order.indexOf(id))
        }
    }

    private fun finishPick(commit: Boolean) {
        val pick = controllerPick ?: return
        controllerPick = null
        if (commit) saveIfChanged(pick.original) else restore(pick.original)
        adapter?.notifyItemChanged(order.indexOf(pick.id))
    }

    private class Row(view: LinearLayout, val label: TextView, val grip: TextView) : ViewHolder(view)

    private inner class Rows : Adapter<Row>() {
        init { setHasStableIds(true) }

        override fun getItemCount() = order.size

        override fun getItemId(position: Int) = order[position].ordinal.toLong()

        @SuppressLint("ClickableViewAccessibility") // The focusable label exposes equivalent reorder actions.
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val line = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = panel.px(4)
                }
            }
            val label = panel.keyButton("") {}.apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                minimumHeight = panel.touchSize()
            }
            line.addView(label, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val grip = panel.text("≡", 29, color = DashboardTheme.muted).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            line.addView(grip, LinearLayout.LayoutParams(panel.touchSize(), panel.touchSize()))
            return Row(line, label, grip).also { row ->
                grip.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN && controllerPick == null) dragHelper.startDrag(row)
                    true
                }
            }
        }

        override fun onBindViewHolder(row: Row, position: Int) {
            val id = order[position]
            row.label.apply {
                text = id.label
                alpha = if (controllerPick?.id == id) .72f else 1f
                isSelected = controllerPick?.id == id
                setOnClickListener { togglePick(id) }
            }
            moveAction(row, AccessibilityActionCompat.ACTION_SCROLL_BACKWARD, UiText.text("Mover para cima"), -1)
            moveAction(row, AccessibilityActionCompat.ACTION_SCROLL_FORWARD, UiText.text("Mover para baixo"), 1)
        }

        private fun moveAction(row: Row, action: AccessibilityActionCompat, label: String, offset: Int) {
            ViewCompat.replaceAccessibilityAction(row.label, action, label) { _, _ ->
                if (controllerPick != null) return@replaceAccessibilityAction false
                val from = row.bindingAdapterPosition
                val original = order.toList()
                if (!move(from, from + offset)) return@replaceAccessibilityAction false
                saveIfChanged(original)
                scrollToPosition(from + offset)
                true
            }
        }
    }
}
