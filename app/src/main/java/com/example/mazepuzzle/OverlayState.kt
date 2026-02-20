package com.example.mazepuzzle

import androidx.compose.ui.graphics.Color

data class OverlayState(
    val title: String, 
    val subtitle: String, 
    val color: Color, 
    val action: () -> Unit
)
