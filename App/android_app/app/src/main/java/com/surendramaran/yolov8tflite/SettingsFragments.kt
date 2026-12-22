package com.surendramaran.yolov8tflite

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.net.toUri
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.surendramaran.yolov8tflite.databinding.FragmentPersonalBinding
import com.surendramaran.yolov8tflite.databinding.FragmentSettingsBinding
import com.surendramaran.yolov8tflite.databinding.FragmentTextBinding
import com.surendramaran.yolov8tflite.databinding.ItemSettingBinding

class SettingsFragment : Fragment(R.layout.fragment_settings) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentSettingsBinding.bind(view)
        binding.back.setOnClickListener { home.goBack() }

        fun row(@DrawableRes icon: Int, @StringRes label: Int, onClick: (View) -> Unit) =
            ItemSettingBinding.inflate(layoutInflater, binding.rows, true).root.setUp(icon, label, onClick)

        row(R.drawable.ic_person, R.string.personal_information) { home.open(PersonalFragment()) }
        row(R.drawable.ic_language, R.string.language, ::pickLanguage)
        row(R.drawable.ic_help, R.string.faqs) {
            home.open(TextFragment.showing(R.string.faqs, R.string.faqs_text))
        }
        row(R.drawable.ic_info, R.string.terms) {
            home.open(TextFragment.showing(R.string.terms, R.string.terms_text))
        }
        row(R.drawable.ic_privacy, R.string.privacy) { home.open(TextFragment.privacy()) }
        row(R.drawable.ic_code, R.string.source_code) { openSourceCode() }
        binding.signOut.root.setUp(R.drawable.ic_sign_out, R.string.sign_out) {
            PotholeApi.signOut()
            home.checkSession()
        }
        binding.signOut.arrow.isVisible = false
    }

    private fun View.setUp(@DrawableRes icon: Int, @StringRes label: Int, onClick: (View) -> Unit) {
        val row = ItemSettingBinding.bind(this)
        row.icon.setImageResource(icon)
        row.label.setText(label)
        setOnClickListener(onClick)
    }

    /** The AGPL asks that people who use the app can get its source code. */
    private fun openSourceCode() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, SOURCE_CODE.toUri()))
        } catch (_: ActivityNotFoundException) {
            // No browser: at least show the address.
            Toast.makeText(requireContext(), SOURCE_CODE, Toast.LENGTH_LONG).show()
        }
    }

    private fun pickLanguage(row: View) {
        val current = LANGUAGES.keys.indexOf(ConfigurationCompat.getLocales(resources.configuration)[0]?.language)
        row.showMenu(LANGUAGES.values.toList(), current) {
            val language = LANGUAGES.keys.elementAt(it)
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language))
        }
    }

    private companion object {
        val LANGUAGES = mapOf("en" to "English", "ar" to "العربية")
        const val SOURCE_CODE = "https://github.com/Alphwarde/Smart-Road-Defects"
    }
}

/** A page of text, such as the FAQs. */
class TextFragment : Fragment(R.layout.fragment_text) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentTextBinding.bind(view)
        binding.back.setOnClickListener { home.goBack() }
        binding.title.setText(requireArguments().getInt(TITLE))
        val body = requireArguments().getInt(BODY)
        binding.body.text = if (body == R.string.privacy_text) requireContext().privacyNotice() else getText(body)
    }

    companion object {
        private const val TITLE = "title"
        private const val BODY = "body"

        fun showing(@StringRes title: Int, @StringRes body: Int) =
            TextFragment().apply { arguments = bundleOf(TITLE to title, BODY to body) }

        fun privacy() = showing(R.string.privacy, R.string.privacy_text)
    }
}

/** The answers given when the account was set up. */
class PersonalFragment : Fragment(R.layout.fragment_personal) {

    private var draft: Profile? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentPersonalBinding.bind(view)
        binding.back.setOnClickListener { home.goBack() }
        binding.title.setText(R.string.personal_information)
        Profiles.current.observe(viewLifecycleOwner) { profile ->
            if (profile == null || draft != null) return@observe
            draft = profile
            binding.email.text = profile.email
            binding.passengers.setUp(profile.passengers) { draft = draft?.copy(passengers = it) }
            binding.distance.setUpChoice(R.array.distances, Profile.DISTANCES, profile.dailyDistance) {
                draft = draft?.copy(dailyDistance = it)
            }
            binding.city.setUpChoice(R.array.cities, Profile.CITIES, profile.city) {
                draft = draft?.copy(city = it)
            }
        }
        binding.save.setOnClickListener { button ->
            val changed = draft ?: return@setOnClickListener
            val latest = Profiles.current.value ?: return@setOnClickListener
            button.isEnabled = false
            // Only what this page shows, in case the vehicles changed since it opened.
            Profiles.save(
                latest.copy(
                    passengers = changed.passengers,
                    dailyDistance = changed.dailyDistance,
                    city = changed.city
                )
            ) { problem ->
                button.isEnabled = true
                if (problem != null) showProblem(problem) else if (isAdded) {
                    Toast.makeText(requireContext(), R.string.saved, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroyView() {
        draft = null
        super.onDestroyView()
    }
}
