package com.clipforge.ai

import android.app.Activity
import android.app.Dialog
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.*
import android.widget.*
import kotlin.math.roundToInt

internal class CaptionStudio(
    private val host: Activity, private val sample: String, private val initial: SubtitleStyle,
    private val count: Int, private val isTitle: Boolean,
    private val importFont: () -> Unit,
    private val commit: (SubtitleStyle, Boolean) -> Unit
) {
    private val dialog = Dialog(host, android.R.style.Theme_Material_NoActionBar)
    private val accent = Color.rgb(184,255,46)
    private val surface = Color.rgb(30,33,43)
    private val muted = Color.rgb(178,184,201)
    private val presets = studioPresets()
    private var draft = initial
    private var page = 0
    private var started = 0L
    private fun dp(n: Int) = (host.resources.displayMetrics.density * n).roundToInt()
    private fun box(vertical: Boolean = true) = LinearLayout(host).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun tile(fill: Int, active: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(13).toFloat()
        setColor(fill)
        if (active) setStroke(dp(2), accent)
    }
    private fun label(value: String, active: Boolean = false) = TextView(host).apply {
        text = value
        gravity = Gravity.CENTER
        textSize = 14f
        setTextColor(if (active) accent else Color.WHITE)
        setPadding(dp(10),0,dp(10),0)
        if (active) background = tile(Color.rgb(41,54,28))
    }
    private fun cell(h: Int) = LinearLayout.LayoutParams(0,dp(h),1f).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) }
    private val tabs = box(false)
    private val body = box()
    private val scroll = ScrollView(host).apply { addView(body) }
    private val hero = object : View(host) {
        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val elapsed = SystemClock.uptimeMillis() - started
            paintCaption(c,width,height,sample.ifBlank { "Твой момент" },draft.copy(horizontalPosition=.5f,verticalPosition=.5f),elapsed*1000)
            if (elapsed < 460 && draft.animation != "Нет") postInvalidateOnAnimation()
        }
    }
    private fun replay() {
        started = SystemClock.uptimeMillis()
        hero.invalidate()
    }
    private fun change(style: SubtitleStyle) {
        draft = style
        replay()
        refresh()
    }
    fun show() {
        val root = box().apply {
            setBackgroundColor(Color.rgb(13,14,19))
            setPadding(dp(12),dp(6),dp(12),dp(8))
            fitsSystemWindows = true
        }
        val top = box(false)
        top.addView(label("Назад").apply { setOnClickListener { dialog.dismiss() } },-2,dp(46))
        top.addView(label(if (isTitle) "Текст" else "Субтитры").apply { typeface = Typeface.DEFAULT_BOLD },cell(42))
        top.addView(label("Сброс").apply { setTextColor(muted); setOnClickListener { change(initial) } },-2,dp(46))
        root.addView(top)
        hero.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xFF403657.toInt(),0xFF1D2332.toInt(),0xFF244842.toInt())).apply { cornerRadius = dp(18).toFloat() }
        hero.contentDescription = "Повторить анимацию: $sample"
        hero.setOnClickListener { replay() }
        val compact = host.resources.configuration.screenHeightDp < 520
        root.addView(hero,-1,dp(if (compact) 65 else 148))
        root.addView(HorizontalScrollView(host).apply { addView(tabs); isHorizontalScrollBarEnabled = false },-1,dp(52))
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val bottom = box(false)
        val all = CheckBox(host).apply {
            text = if (isTitle) "Все тексты ($count)" else "Все субтитры ($count)"
            setTextColor(Color.WHITE)
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
            isChecked = count > 1
            visibility = if (count > 1) View.VISIBLE else View.INVISIBLE
        }
        bottom.addView(all,cell(50))
        bottom.addView(label("Применить").apply {
            background = tile(accent); setTextColor(Color.BLACK); typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { commit(draft,all.isChecked); dialog.dismiss() }
        },-2,dp(48))
        root.addView(bottom)
        dialog.setContentView(root)
        refresh(); dialog.show(); replay()
    }
    private fun refresh() {
        tabs.removeAllViews(); body.removeAllViews()
        listOf("Шаблоны","Шрифты","Цвет","Анимация","Регистр").forEachIndexed { i, name ->
            tabs.addView(label(name,i == page).apply {
                setOnClickListener { page = i; refresh(); scroll.scrollTo(0,0) }
            },-2,dp(42))
        }
        when (page) {
            0 -> grid(presets.size,3) { i ->
                val (name,s) = presets[i]
                val active = s.copy(horizontalPosition=draft.horizontalPosition,verticalPosition=draft.verticalPosition) == draft
                box().apply {
                    background = tile(surface,active)
                    addView(object : View(host) {
                        override fun onDraw(c: Canvas) {
                            paintCaption(c,width,height,"Привет",s.copy(verticalPosition=.5f,textSize=.146f),500000L)
                        }
                    },-1,dp(54))
                    addView(label(name).apply { textSize = 12f; setTextColor(if (active) accent else muted); setPadding(0,0,0,dp(6)) },-1,dp(30))
                    setOnClickListener { change(s) }
                }
            }
            1 -> {
                body.addView(label("＋ Добавить свой шрифт").apply {
                    background = tile(Color.rgb(38, 49, 29))
                    setTextColor(accent)
                    typeface = Typeface.DEFAULT_BOLD
                    minHeight = dp(48)
                    setOnClickListener { dialog.dismiss(); importFont() }
                }, -1, dp(48))
                slider("Размер",(draft.textSize*1000).roundToInt(),20,120) { draft = draft.copy(textSize=it/1000f) }
                val customFonts = java.io.File(host.filesDir, "fonts")
                    .listFiles { file ->
                        file.isFile && file.extension.lowercase() in setOf("ttf", "otf")
                    }?.sortedBy { it.name.lowercase() } ?: emptyList()
                val fonts = StudioFonts.names
                val total = customFonts.size + fonts.size
                grid(total,2) { i ->
                    if (i < customFonts.size) {
                        val file = customFonts[i]
                        val custom = draft.copy(fontPath=file.absolutePath, fontName=file.nameWithoutExtension)
                        val active = draft.fontPath == file.absolutePath
                        box().apply {
                            background = tile(surface,active)
                            addView(label("Привет").apply {
                                typeface = StudioFonts.face(custom)
                                textSize = 19f
                            },-1,dp(42))
                            addView(label(file.nameWithoutExtension).apply {
                                textSize = 11f
                                setTextColor(if (active) accent else muted)
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            },-1,dp(26))
                            setOnClickListener { change(custom) }
                        }
                    } else {
                        val font = fonts[i - customFonts.size]
                        val s = draft.copy(fontPath=null,fontName=font)
                        box().apply {
                            background = tile(surface,draft.fontPath == null && draft.fontName == font)
                            addView(label("Привет").apply { typeface = StudioFonts.face(s); textSize = 19f },-1,dp(42))
                            addView(label(font).apply { textSize = 11f; setTextColor(muted) },-1,dp(26))
                            setOnClickListener { change(s) }
                        }
                    }
                }
            }
            2 -> {
                palette("Текст",draft.textColor) { change(draft.copy(textColor=it)) }
                toggle("Обводка",draft.strokeEnabled) { change(draft.copy(strokeEnabled=it)) }
                if (draft.strokeEnabled) {
                    palette("Цвет контура",draft.strokeColor) { change(draft.copy(strokeColor=it)) }
                    slider("Толщина обводки",(draft.strokeWidth*10).roundToInt(),5,300) { change(draft.copy(strokeWidth=it/10f)) }
                }
                toggle("Подложка",draft.backgroundEnabled) { change(draft.copy(backgroundEnabled=it)) }
                if (draft.backgroundEnabled) {
                    palette("Цвет фона",draft.backgroundColor) { change(draft.copy(backgroundColor=(draft.backgroundColor and -0x1000000) or (it and 0xffffff))) }
                    slider("Непрозрачность, %",(Color.alpha(draft.backgroundColor)*100f/255).roundToInt(),0,100) {
                        draft=draft.copy(backgroundColor=((it*255/100) shl 24) or (draft.backgroundColor and 0xffffff))
                    }
                }
            }
            3 -> grid(studioMotions.size,2) { i ->
                val name = studioMotions[i]
                label(name).apply {
                    background = tile(surface,draft.animation == name); minHeight = dp(60)
                    setOnClickListener { change(draft.copy(animation=name)) }
                }
            }
            else -> {
                listOf("Как введено", "Строчные", "Первая заглавная", "ЗАГЛАВНЫЕ").forEach { option ->
                    val preview = when (option) {
                        "Строчные" -> "привет"
                        "Первая заглавная" -> "Привет"
                        "ЗАГЛАВНЫЕ" -> "ПРИВЕТ"
                        else -> "Привет"
                    }
                    body.addView(label("$preview   ·   $option", draft.textCase == option).apply {
                        background = tile(surface, draft.textCase == option)
                        minHeight = dp(54)
                        setOnClickListener { change(draft.copy(textCase = option)) }
                    }, -1, dp(54))
                }
            }
        }
    }
    private fun grid(n: Int, cols: Int, item: (Int) -> View) {
        for (start in 0 until n step cols) {
            val row = box(false)
            repeat(cols) { col ->
                val i = start + col
                row.addView(if (i < n) item(i) else Space(host),cell(1).apply { height = -2 })
            }
            body.addView(row,-1,-2)
        }
    }
    private fun toggle(title: String, enabled: Boolean, update: (Boolean)->Unit) {
        body.addView(CheckBox(host).apply {
            text = title; setTextColor(Color.WHITE); isChecked = enabled
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnCheckedChangeListener { _, value -> update(value) }
        },-1,dp(48))
    }
    private fun palette(title: String, value: Int, update: (Int)->Unit) {
        body.addView(label(title),-1,dp(34))
        val colors = listOf("FFFFFF","101016","BEFF30","FFE141","FF9549","FF455C","FF91C8","BC91FF","677AFF","66DAFF","52FFD9","296252")
        grid(colors.size,6) { i ->
            val color = Color.parseColor("#"+colors[i])
            label(if ((value or -0x1000000) == color) "✓" else "").apply {
                background=tile(color); minHeight=dp(43); contentDescription="#"+colors[i]
                setTextColor(if (Color.luminance(color) > .4f) Color.BLACK else Color.WHITE)
                setOnClickListener { update(color) }
            }
        }
    }
    private fun slider(title: String, value: Int, low: Int, high: Int, update: (Int)->Unit) {
        val caption=label("$title   $value")
        body.addView(caption,-1,dp(32))
        body.addView(SeekBar(host).apply {
            max=high-low; progress=value-low
            thumbTintList=android.content.res.ColorStateList.valueOf(accent); progressTintList=thumbTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, p: Int, user: Boolean) {
                    caption.text = "$title   ${p+low}"; update(p+low); hero.invalidate()
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        },-1,dp(46))
    }
}