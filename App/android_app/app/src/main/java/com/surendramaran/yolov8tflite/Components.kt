package com.surendramaran.yolov8tflite

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.ListPopupWindow
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.surendramaran.yolov8tflite.databinding.StepperBinding
import com.surendramaran.yolov8tflite.databinding.ViewAlertBinding

/** Opens a list under this view, with the [selected] item in orange. */
fun View.showMenu(items: List<String>, selected: Int = -1, narrow: Boolean = false, onPick: (Int) -> Unit) {
    val adapter = object : ArrayAdapter<String>(context, R.layout.item_menu, items) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            (super.getView(position, convertView, parent) as TextView).apply {
                val color = if (position == selected) R.color.brand_orange else R.color.text
                setTextColor(ContextCompat.getColor(context, color))
            }
    }
    val density = resources.displayMetrics.density
    ListPopupWindow(context).apply {
        anchorView = this@showMenu
        isModal = true
        width = if (narrow) (160 * density).toInt() else this@showMenu.width
        if (narrow) setDropDownGravity(android.view.Gravity.END)
        if (items.size > 6) height = (6.5 * 48 * density).toInt()
        setBackgroundDrawable(AppCompatResources.getDrawable(context, R.drawable.menu_list))
        setAdapter(adapter)
        setOnItemClickListener { _, _, position, _ ->
            dismiss()
            onPick(position)
        }
        show()
        if (selected >= 0) setSelection(selected)
    }
}

/** Number of passengers. */
fun StepperBinding.setUp(start: Int, onChange: (Int) -> Unit) {
    var value = start
    fun show() {
        count.text = value.toString()
        less.isEnabled = value > 0
        more.isEnabled = value < 99
    }
    fun change(by: Int) {
        value += by
        show()
        onChange(value)
    }
    less.setOnClickListener { change(-1) }
    more.setOnClickListener { change(1) }
    show()
}

fun Context.show(problem: Problem) =
    Toast.makeText(this, problem.text ?: getString(problem.textRes), Toast.LENGTH_LONG).show()

/** The coloured card that warns about a pothole ahead, or confirms one that was just found. */
class AlertCard(context: Context, attrs: AttributeSet?) : MaterialCardView(context, attrs) {

    private val binding = ViewAlertBinding.inflate(LayoutInflater.from(context), this)

    fun show(alert: Alert?) {
        when (alert) {
            is Alert.Ahead -> with(alert.severity) {
                show(icon, label, color, background)
                binding.alertText.text = context.getString(R.string.pothole_ahead, alert.meters.toString())
            }
            is Alert.Detected -> {
                show(R.drawable.ic_detected, R.string.pothole_detected, R.color.detected, R.color.detected_light)
                binding.alertText.text = alert.severity
                    ?.let { context.getString(R.string.classification, context.getString(it.label)) }
                    ?: context.getString(R.string.classifying)
            }
            null -> Unit
        }
    }

    private fun show(
        @DrawableRes icon: Int, @StringRes title: Int, @ColorRes color: Int, @ColorRes background: Int
    ) {
        val strong = ContextCompat.getColor(context, color)
        binding.alertIcon.setImageResource(icon)
        binding.alertIcon.imageTintList = ColorStateList.valueOf(strong)
        // Read out once per pothole, not every time the distance changes.
        val text = context.getString(title)
        if (binding.alertTitle.text.toString() != text) binding.alertTitle.text = text
        binding.alertTitle.setTextColor(strong)
        strokeColor = strong
        setCardBackgroundColor(ContextCompat.getColor(context, background))
    }
}
