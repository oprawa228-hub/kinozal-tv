package ru.oprawa.kinozal

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import ru.oprawa.kinozal.NativeAction.*

/** 24-unit drawings shared by the transport, rearrangement screen and previews. */
@Composable
internal fun PlayerGlyph(action: NativeAction, tint: Color, modifier: Modifier) {
    Canvas(modifier) {
        val pen = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(x: Float, y: Float, endX: Float, endY: Float) =
            drawLine(tint, Offset(x,y), Offset(endX,endY), pen.width, StrokeCap.Round)
        fun dot(x: Float, y: Float, radius: Float = 1.15f) = drawCircle(tint, radius, Offset(x,y))
        val scale = size.minDimension / 24f
        withTransform({
            translate((size.width - size.minDimension) / 2, (size.height - size.minDimension) / 2)
            scale(scale,scale,Offset.Zero)
        }) {
            when (action) {
                LIKE -> {
                    drawRoundRect(tint,Offset(2f,10f),Size(4f,11f),CornerRadius(1f),style=pen)
                    drawPath(Path().apply {
                        moveTo(6f,11f)
                        lineTo(9f,8f)
                        lineTo(11.5f,2.5f)
                        cubicTo(14.5f,2.5f,15f,4.7f,14.2f,7.2f)
                        lineTo(13.7f,9f)
                        lineTo(19.2f,9f)
                        quadraticTo(22.5f,9f,21.7f,12.2f)
                        lineTo(20f,18.9f)
                        quadraticTo(19.4f,21f,17.4f,21f)
                        lineTo(10f,21f)
                        lineTo(6f,20f)
                    }, tint, style = pen)
                }
                CHANNEL -> {
                    drawCircle(tint, 4.1f, Offset(12f,7.3f), style = pen)
                    drawPath(Path().apply {
                        moveTo(3.8f,20.7f)
                        cubicTo(3.8f,12.1f,20.2f,12.1f,20.2f,20.7f)
                        close()
                    }, tint, style = pen)
                }
                AUDIO -> {
                    drawPath(Path().apply {
                        moveTo(2.4f,9f)
                        lineTo(6.6f,9f)
                        lineTo(11.5f,4.7f)
                        lineTo(11.5f,19.3f)
                        lineTo(6.6f,15f)
                        lineTo(2.4f,15f)
                        close()
                    }, tint, style = pen)
                    drawArc(tint,-45f,90f,false,Offset(8f,7.5f),Size(9f,9f),style=pen)
                    drawArc(tint,-47f,94f,false,Offset(3.5f,3.3f),Size(17.4f,17.4f),style=pen)
                }
                CAPTIONS -> {
                    drawRoundRect(tint,Offset(1.8f,4.4f),Size(20.4f,15.2f),CornerRadius(2.6f),style=pen)
                    line(5.5f,11.1f,7.4f,11.1f)
                    line(11f,11.1f,18.5f,11.1f)
                    line(5.5f,15.1f,13f,15.1f)
                    line(16.6f,15.1f,18.5f,15.1f)
                }
                DETAILS -> {
                    drawCircle(tint, 9.5f, Offset(12f,12f), style = pen)
                    dot(12f,7.6f)
                    line(12f,11.5f,12f,16.3f)
                }
                COMMENTS, CHAT -> {
                    drawPath(Path().apply {
                        moveTo(2.5f,21.5f)
                        lineTo(2.5f,5.6f)
                        quadraticTo(2.5f,3.5f,4.6f,3.5f)
                        lineTo(19.4f,3.5f)
                        quadraticTo(21.5f,3.5f,21.5f,5.6f)
                        lineTo(21.5f,15.3f)
                        quadraticTo(21.5f,17.4f,19.4f,17.4f)
                        lineTo(7.1f,17.4f)
                        close()
                    },tint,style=pen)
                    if (action == COMMENTS) {
                        line(6.8f,8.5f,17.2f,8.5f)
                        line(6.8f,12.5f,13f,12.5f)
                    } else for (x in listOf(7.4f,12f,16.6f)) dot(x,10.5f)
                }
                SPEED -> {
                    drawArc(tint,145f,250f,false,Offset(2f,3.5f),Size(20f,20f),style=pen)
                    dot(12f,13.7f,1.8f)
                    line(12f,13.7f,16.5f,9f)
                }
                NIGHT -> drawPath(Path().apply {
                    moveTo(10f,2.7f)
                    cubicTo(5.8f,3.6f,2.6f,7.4f,2.6f,12f)
                    cubicTo(2.6f,17.2f,6.8f,21.4f,12f,21.4f)
                    cubicTo(16.6f,21.4f,20.4f,18.2f,21.3f,14f)
                    cubicTo(14.1f,16.9f,7.1f,9.9f,10f,2.7f)
                    close()
                },tint,style=pen)
                DIM -> {
                    drawCircle(tint,9f,Offset(12f,12f),style=pen)
                    drawArc(tint,90f,180f,true,Offset(3f,3f),Size(18f,18f))
                }
                EDGE -> {
                    drawPath(Path().apply {
                        moveTo(4f,5f)
                        lineTo(14.5f,12f)
                        lineTo(4f,19f)
                        close()
                    }, tint)
                    line(19f,5f,19f,19f)
                }
                SAVE -> drawPath(Path().apply {
                    moveTo(5.4f,21f)
                    lineTo(5.4f,4.7f)
                    quadraticTo(5.4f,3f,7.1f,3f)
                    lineTo(16.9f,3f)
                    quadraticTo(18.6f,3f,18.6f,4.7f)
                    lineTo(18.6f,21f)
                    lineTo(12f,16.6f)
                    close()
                }, tint, style = pen)
                PLAY -> for (x in listOf(5f,14.4f)) {
                    drawRoundRect(tint, Offset(x,3.5f),Size(4.6f,17f),CornerRadius(1.2f))
                }
                QUALITY -> {
                    drawRoundRect(tint,Offset(2f,4f),Size(20f,13f),CornerRadius(2.4f),style=pen)
                    line(8f,20.4f,16f,20.4f)
                }
                MORE -> for (x in listOf(5f,12f,19f)) dot(x,12f,1.7f)
            }
        }
    }
}
