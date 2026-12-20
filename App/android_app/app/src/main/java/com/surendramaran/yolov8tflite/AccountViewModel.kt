package com.surendramaran.yolov8tflite

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import org.json.JSONObject
import java.util.concurrent.Executors

enum class AccountStep { SIGN_IN, SIGN_UP, FORGOT, CODE, NEW_PASSWORD, DONE }

/** [error] is the server's own message; [errorRes] is one of the app's. */
data class AccountState(
    val step: AccountStep,
    val busy: Boolean = false,
    val error: String? = null,
    @StringRes val errorRes: Int? = null
)

/**
 * Signing up and resetting a password both prove the email with a code, then set the password.
 * Signing up asks for the password before the code, and resetting asks for it after.
 */
class AccountViewModel : ViewModel() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mutableState = MutableLiveData(AccountState(AccountStep.SIGN_IN))
    val state: LiveData<AccountState> = mutableState

    private val step get() = mutableState.value!!.step
    private var email = ""
    private var code = ""
    private var signUpPassword: String? = null

    fun show(step: AccountStep) {
        mutableState.value = AccountState(step)
    }

    /** Returns false when there is no earlier step. */
    fun back(): Boolean {
        if (step == AccountStep.SIGN_IN || step == AccountStep.DONE) return false
        val toSignUp = step == AccountStep.CODE && signUpPassword != null
        show(if (toSignUp) AccountStep.SIGN_UP else AccountStep.SIGN_IN)
        return true
    }

    fun signIn(email: String, password: String, remember: Boolean) = run(AccountStep.DONE) {
        val reply = ServerConnection.post("/sessions", json("email" to email, "password" to password))
        Session.start(reply.getString("token"), remember)
    }

    fun signUp(email: String, password: String, confirmation: String) {
        if (!isUsable(password, confirmation)) return
        signUpPassword = password
        requestCode(email)
    }

    fun forgotPassword(email: String) {
        signUpPassword = null
        requestCode(email)
    }

    fun resendCode() = requestCode(email)

    fun submitCode(code: String) {
        this.code = code
        val password = signUpPassword
        if (password != null) {
            setPassword(password)
        } else {
            run(AccountStep.NEW_PASSWORD) {
                ServerConnection.post("/codes/check", json("email" to email, "code" to code))
            }
        }
    }

    fun resetPassword(password: String, confirmation: String) {
        if (isUsable(password, confirmation)) setPassword(password)
    }

    private fun requestCode(email: String) {
        this.email = email
        run(AccountStep.CODE) { ServerConnection.post("/codes", json("email" to email)) }
    }

    private fun setPassword(password: String) = run(AccountStep.DONE) {
        val reply = ServerConnection.post(
            "/accounts", json("email" to email, "code" to code, "password" to password)
        )
        Session.start(reply.getString("token"), remember = true)
    }

    private fun isUsable(password: String, confirmation: String): Boolean {
        val problem = when {
            password.length < MIN_PASSWORD_LENGTH -> R.string.password_too_short
            password != confirmation -> R.string.passwords_differ
            else -> return true
        }
        mutableState.value = AccountState(step, errorRes = problem)
        return false
    }

    /** Runs [work] in the background, then moves to [next], or stays here and shows the error. */
    private fun run(next: AccountStep, work: () -> Unit) {
        val current = mutableState.value!!
        if (current.busy) return
        mutableState.value = AccountState(current.step, busy = true)
        executor.execute {
            val result = try {
                work()
                AccountState(next)
            } catch (e: ServerException) {
                AccountState(current.step, error = e.message)
            } catch (e: Exception) {
                Log.e("AccountViewModel", "Request failed", e)
                AccountState(current.step, errorRes = R.string.server_unreachable)
            }
            mutableState.postValue(result)
        }
    }

    private fun json(vararg fields: Pair<String, String>) = JSONObject(fields.toMap())

    override fun onCleared() = executor.shutdown()

    private companion object {
        const val MIN_PASSWORD_LENGTH = 8
    }
}
