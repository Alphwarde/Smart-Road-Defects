package com.surendramaran.yolov8tflite

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Finds potholes in camera frames.
 *
 * Buffers are reused between frames, so an instance must stay on a single thread.
 */
class Detector(context: Context) : Closeable {

    private val interpreter = Interpreter(
        context.loadModel(),
        Interpreter.Options().apply { numThreads = 4 }
    )

    // Input is [1, 3, height, width]; output is [1, channels, candidates].
    private val inputHeight = interpreter.getInputTensor(0).shape()[2]
    private val inputWidth = interpreter.getInputTensor(0).shape()[3]
    private val outputShape = interpreter.getOutputTensor(0).shape()

    private val inputBitmap = Bitmap.createBitmap(inputWidth, inputHeight, Bitmap.Config.ARGB_8888)
    private val inputCanvas = Canvas(inputBitmap)
    private val pixels = IntArray(inputWidth * inputHeight)
    private val inputValues = FloatArray(pixels.size * 3)
    private val inputBuffer = floatBuffer(inputValues.size)
    private val outputValues = FloatArray(outputShape[1] * outputShape[2])
    private val outputBuffer = floatBuffer(outputValues.size)

    private val parser = YoloOutputParser(
        labels = context.assets.open(LABELS_PATH).bufferedReader().useLines { lines ->
            lines.takeWhile { it.isNotEmpty() }.toList()
        },
        channels = outputShape[1],
        candidates = outputShape[2]
    )

    /** [rotationDegrees] is how far [frame] must be turned clockwise to be upright. */
    fun detect(frame: Bitmap, rotationDegrees: Int): List<BoundingBox> {
        loadInput(frame, rotationDegrees)
        outputBuffer.rewind()
        interpreter.run(inputBuffer, outputBuffer)
        outputBuffer.rewind()
        outputBuffer.asFloatBuffer().get(outputValues)
        return parser.parse(outputValues)
    }

    override fun close() = interpreter.close()

    /** Rotates and scales in one draw, then writes all red, green and blue values in turn, in the 0..1 range. */
    private fun loadInput(frame: Bitmap, rotationDegrees: Int) {
        val bounds = RectF(0f, 0f, frame.width.toFloat(), frame.height.toFloat())
        val matrix = Matrix().apply {
            setRotate(rotationDegrees.toFloat())
            mapRect(bounds)
            postTranslate(-bounds.left, -bounds.top)
            postScale(inputWidth / bounds.width(), inputHeight / bounds.height())
        }
        inputCanvas.drawBitmap(frame, matrix, null)
        inputBitmap.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)

        val green = pixels.size
        val blue = 2 * pixels.size
        for ((index, pixel) in pixels.withIndex()) {
            inputValues[index] = (pixel shr 16 and 0xFF) / 255f
            inputValues[green + index] = (pixel shr 8 and 0xFF) / 255f
            inputValues[blue + index] = (pixel and 0xFF) / 255f
        }
        inputBuffer.rewind()
        inputBuffer.asFloatBuffer().put(inputValues)
    }

    private companion object {
        const val MODEL_PATH = "potholes_yolo26n.tflite"
        const val LABELS_PATH = "labels.txt"

        fun floatBuffer(size: Int): ByteBuffer =
            ByteBuffer.allocateDirect(size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())

        fun Context.loadModel(): MappedByteBuffer = assets.openFd(MODEL_PATH).use { file ->
            FileInputStream(file.fileDescriptor).channel.use { channel ->
                channel.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength)
            }
        }
    }
}
