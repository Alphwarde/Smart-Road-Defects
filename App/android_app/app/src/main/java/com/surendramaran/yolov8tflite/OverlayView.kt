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
    private var frameAspect = 1f
    private val textBounds = Rect()

    private val boxPaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.brand_orange)
        strokeWidth = 8f
        style = Paint.Style.STROKE
    }
    private val textBackgroundPaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.text)
    }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 50f
    }

    /** [aspect] is the upright frame's width divided by its height. */
    fun setBoxes(newBoxes: List<BoundingBox>, aspect: Float) {
        if (boxes.isEmpty() && newBoxes.isEmpty()) return
        boxes = newBoxes
        frameAspect = aspect
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // The preview fills the view and is cropped evenly, so the boxes have to be as well.
        val frameWidth = maxOf(width.toFloat(), height * frameAspect)
        val frameHeight = frameWidth / frameAspect
        val shiftX = (width - frameWidth) / 2
        val shiftY = (height - frameHeight) / 2
        for (box in boxes) {
            val left = shiftX + box.x1 * frameWidth
            val top = shiftY + box.y1 * frameHeight
            canvas.drawRect(
                left, top, shiftX + box.x2 * frameWidth, shiftY + box.y2 * frameHeight, boxPaint
            )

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
