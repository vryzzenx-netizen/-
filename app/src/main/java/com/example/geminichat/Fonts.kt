package com.example.geminichat

import android.content.Context
import android.graphics.Typeface

object Fonts {
    lateinit var regular: Typeface
    lateinit var medium: Typeface
    lateinit var semi: Typeface
    lateinit var bold: Typeface
    private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        regular = load(ctx, "Regular", Typeface.NORMAL)
        medium = load(ctx, "Medium", Typeface.NORMAL)
        semi = load(ctx, "SemiBold", Typeface.BOLD)
        bold = load(ctx, "Bold", Typeface.BOLD)
        ready = true
    }

    private fun load(ctx: Context, name: String, style: Int): Typeface = try {
        Typeface.createFromAsset(ctx.assets, "fonts/Montserrat-$name.ttf")
    } catch (e: Exception) {
        Typeface.create(Typeface.DEFAULT, style)
    }
}