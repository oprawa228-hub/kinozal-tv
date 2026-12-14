package ru.oprawa.kinozal

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp

// The adjacent text already names the app. Keep the mark out of the focus order.
@Composable
internal fun TubeMark(size: Dp) {
    Image(painterResource(R.drawable.mark), null, Modifier.size(size).clip(RoundedCornerShape(18)))
}
