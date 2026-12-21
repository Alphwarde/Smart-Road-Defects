package com.surendramaran.yolov8tflite

import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Calendar

/** The make and model lists, which are kept in assets/cars.txt. */
private fun Context.carModels(): Map<String, List<String>> =
    assets.open("cars.txt").bufferedReader().useLines { lines ->
        lines.filter { it.isNotBlank() }.associate { line ->
            val (make, models) = line.split(':')
            make.trim() to models.split(',').map { it.trim() }
        }
    }

/** Two lists that pick a car: its make, then its model and year. */
class CarPicker(
    private val makeField: TextView,
    private val modelField: TextView,
    private var make: String?,
    private var model: String?,
    private var year: Int?,
    /** Called with each choice, so it can be kept when the screen is rebuilt. */
    private val onChange: (make: String?, model: String?, year: Int?) -> Unit = { _, _, _ -> }
) {
    private val context = makeField.context
    private val cars = context.carModels()
    private val other = context.getString(R.string.other)

    val vehicle: Vehicle?
        get() {
            return Vehicle(make ?: return null, model ?: return null, year ?: return null)
        }

    init {
        makeField.setOnClickListener {
            pick(makeField, cars.keys.toList(), make) {
                if (it != make) {
                    make = it
                    model = null
                    year = null
                }
                show()
            }
        }
        modelField.setOnClickListener {
            if (make == null) makeField.performClick() else pick(modelField, cars[make].orEmpty(), model) {
                model = it
                pickYear()
            }
        }
        show()
    }

    private fun pickYear() {
        val newest = Calendar.getInstance().get(Calendar.YEAR) + 1
        val years = (newest downTo 1980).toList()
        modelField.text = model
        modelField.post {
            modelField.showMenu(years.map(Int::toString), years.indexOf(year)) {
                year = years[it]
                show()
            }
        }
    }

    private fun show() {
        makeField.text = make ?: context.getString(R.string.select_make)
        modelField.text = listOfNotNull(model, year).joinToString(" ")
            .ifEmpty { context.getString(R.string.select_model) }
        onChange(make, model, year)
    }

    private fun pick(field: TextView, names: List<String>, current: String?, onPick: (String) -> Unit) {
        field.showMenu(names + other, names.indexOf(current)) { index ->
            if (index < names.size) onPick(names[index]) else askForName(field, onPick)
        }
    }

    private fun askForName(field: TextView, onPick: (String) -> Unit) {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(InputFilter.LengthFilter(60))
            hint = context.getString(if (field === makeField) R.string.select_make else R.string.select_model)
        }
        val margin = (24 * context.resources.displayMetrics.density).toInt()
        val frame = FrameLayout(context).apply {
            setPadding(margin, 0, margin, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.other)
            .setView(frame)
            .setPositiveButton(R.string.confirm) { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onPick)
            }
            .setNegativeButton(R.string.back, null)
            .show()
        input.requestFocus()
    }
}
