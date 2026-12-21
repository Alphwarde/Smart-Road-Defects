package com.surendramaran.yolov8tflite

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.surendramaran.yolov8tflite.AccountStep.CODE
import com.surendramaran.yolov8tflite.AccountStep.DONE
import com.surendramaran.yolov8tflite.AccountStep.FORGOT
import com.surendramaran.yolov8tflite.AccountStep.NEW_PASSWORD
import com.surendramaran.yolov8tflite.AccountStep.SIGN_IN
import com.surendramaran.yolov8tflite.AccountStep.SIGN_UP
import com.surendramaran.yolov8tflite.databinding.ActivityAccountBinding

/** Sign in, sign up and password reset. One form that shows the fields each step needs. */
class AccountActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAccountBinding
    private val viewModel: AccountViewModel by viewModels()
    private var shownStep: AccountStep? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAccountBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.submit.setOnClickListener { submit() }
        binding.signUp.setOnClickListener { viewModel.show(SIGN_UP) }
        binding.haveAccount.setOnClickListener { viewModel.show(SIGN_IN) }
        binding.forgotPassword.setOnClickListener { viewModel.show(FORGOT) }
        binding.resendCode.setOnClickListener { viewModel.resendCode() }
        onBackPressedDispatcher.addCallback(this) { if (!viewModel.back()) finish() }

        viewModel.state.observe(this, ::render)
    }

    private fun submit() {
        val email = binding.email.value.trim()
        val password = binding.password.value
        val confirmation = binding.confirmPassword.value
        when (shownStep) {
            SIGN_IN -> viewModel.signIn(email, password, binding.rememberMe.isChecked)
            SIGN_UP -> viewModel.signUp(email, password, confirmation)
            FORGOT -> viewModel.forgotPassword(email)
            CODE -> viewModel.submitCode(binding.code.value.trim())
            NEW_PASSWORD -> viewModel.resetPassword(password, confirmation)
            DONE, null -> Unit
        }
    }

    private fun render(state: AccountState) = with(binding) {
        val step = state.step
        if (step == DONE) {
            Profiles.reset()
            startActivity(Intent(this@AccountActivity, HomeActivity::class.java))
            finish()
            return@with
        }

        // Nothing typed for one step should be left behind in another. The email is the exception.
        if (shownStep != null && shownStep != step) {
            listOf(password, confirmPassword, code).forEach { it.text?.clear() }
        }
        shownStep = step

        emailLayout.isVisible = step in setOf(SIGN_IN, SIGN_UP, FORGOT)
        passwordLayout.isVisible = step in setOf(SIGN_IN, SIGN_UP, NEW_PASSWORD)
        confirmPasswordLayout.isVisible = step in setOf(SIGN_UP, NEW_PASSWORD)
        codeLayout.isVisible = step == CODE
        resendCode.isVisible = step == CODE
        rememberMe.isVisible = step == SIGN_IN
        forgotPassword.isVisible = step in setOf(SIGN_IN, SIGN_UP)
        prompt.isVisible = step !in setOf(SIGN_IN, SIGN_UP)
        signUp.isVisible = step == SIGN_IN
        haveAccount.isVisible = step == SIGN_UP

        prompt.setText(
            when (step) {
                FORGOT -> R.string.enter_email
                CODE -> R.string.enter_code
                else -> R.string.set_new_password
            }
        )
        submit.setText(
            when (step) {
                SIGN_IN -> R.string.sign_in
                SIGN_UP -> R.string.sign_up
                FORGOT -> R.string.next
                else -> R.string.confirm
            }
        )

        error.text = state.error ?: state.errorRes?.let(::getString)
        error.isVisible = !error.text.isNullOrEmpty()
        progress.isVisible = state.busy
        listOf(submit, signUp, haveAccount, forgotPassword, resendCode).forEach {
            it.isEnabled = !state.busy
        }
    }

    private val EditText.value get() = text.toString()
}
