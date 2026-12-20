package com.surendramaran.yolov8tflite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/** Draws labelled boxes on top of the camera preview. */
class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    private var boxes = emptyList<BoundingBox>()
    private val textBounds = Rect()

    private val boxPaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.bounding_box_color)
        strokeWidth = 8f
        style = Paint.Style.STROKE
    }
    private val textBackgroundPaint = Paint().apply { color = Color.BLACK }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 50f
    }

    fun setBoxes(newBoxes: List<BoundingBox>) {
        if (boxes.isEmpty() && newBoxes.isEmpty()) return
        boxes = newBoxes
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (box in boxes) {
            val left = box.x1 * width
            val top = box.y1 * height
            canvas.drawRect(left, top, box.x2 * width, box.y2 * height, boxPaint)

            textPaint.getTextBounds(box.label, 0, box.label.length, textBounds)
            canvas.drawRect(
                left,
                top,
                left + textBounds.width() + TEXT_PADDING,
                top + textBounds.height() + TEXT_PADDING,
                textBackgroundPaint
            )
            canvas.drawText(box.label, left, top + textBounds.height(), textPaint)
        }
    }

    private companion object {
        const val TEXT_PADDING = 8
    }
}
