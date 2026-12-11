package com.xcloud.tclnative.ui.dashboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import com.xcloud.tclnative.i18n.LocaleAwareView
import com.xcloud.tclnative.i18n.UiText
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
internal class XboxCloudSearchField(
    context: Context,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit
) : LinearLayout(context), LocaleAwareView {
    private var applyingQuery = false
    private var canSearchPeople = false
    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)
    val field = EditText(context).apply {
        id = View.generateViewId()
        setTextColor(Color.WHITE)
        setHintTextColor(0xffaeb0b5.toInt())
        setTextSize(15f)
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        filters = arrayOf(InputFilter.LengthFilter(100))
        background = xboxCloudFocus(context, Color.TRANSPARENT, 24)
        setPaddingRelative(dp(13), 0, dp(8), 0)
        // A consistently placed leading icon even while the field is empty.
        setCompoundDrawablesRelativeWithIntrinsicBounds(
            ConsoleIconDrawable(ConsoleGlyph.SEARCH, dp(16), textColors), null, null, null)
        compoundDrawablePadding = dp(8)
        setOnClickListener { showKeyboard() }
        setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                hideKeyboard()
                onSearch()
                true
            }
        }
    }
    private val clear = xboxCloudButton(context, "×", prominent = false) { field.text.clear(); field.requestFocus() }.apply {
        textSize = 21f
        visibility = GONE
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = xboxCloudPlate(context, 0xd9141618.toInt(), 24)
        id = View.generateViewId()
        addView(field, LayoutParams(0, -1, 1f))
        addView(clear, LayoutParams(dp(44), -1))
        field.doAfterTextChanged { query ->
            clear.visibility = if (query.isNullOrEmpty()) GONE else VISIBLE
            if (!applyingQuery) onQuery(query?.toString().orEmpty())
        }
        refreshLanguage()
    }

    override fun refreshLanguage() {
        field.hint = if (canSearchPeople) UiText.text("Pesquisar jogos e pessoas") else UiText.text("Pesquisar jogos")
        clear.contentDescription = UiText.text("Limpar pesquisa")
    }

    fun enablePeopleHint() {
        canSearchPeople = true
        refreshLanguage()
    }

    fun setQuery(query: String) {
        if (field.text.toString() == query) return
        applyingQuery = true
        try {
            field.setText(query)
            field.setSelection(field.length())
        } finally { applyingQuery = false }
    }

    fun hideKeyboard() { keyboard?.hideSoftInputFromWindow(field.windowToken, 0) }

    private fun showKeyboard() { keyboard?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
