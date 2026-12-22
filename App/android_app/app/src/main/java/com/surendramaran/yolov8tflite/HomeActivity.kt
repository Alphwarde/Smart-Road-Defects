package com.surendramaran.yolov8tflite

import android.content.Intent
import android.os.Bundle
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import com.surendramaran.yolov8tflite.databinding.ActivityHomeBinding

/** The four tabs. Sends the driver to agree, sign in or finish setting up when that comes first. */
class HomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHomeBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Consent.isGiven(this)) {
            leaveFor(ConsentActivity::class.java)
            return
        }
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tabs.setOnItemSelectedListener {
            supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
            supportFragmentManager.commit { replace(R.id.page, pageFor(it.itemId)) }
            true
        }
        binding.tabs.setOnItemReselectedListener {
            supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        if (savedInstanceState == null) {
            supportFragmentManager.commit { replace(R.id.page, DashboardFragment()) }
        }
        onBackPressedDispatcher.addCallback(this) { goBack() }

        Profiles.current.observe(this) {
            if (it != null && !it.isComplete) leaveFor(OnboardingActivity::class.java)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!checkSession()) return
        Profiles.load { problem ->
            // With a saved profile the app is still useful offline, so only a first load complains.
            if (checkSession() && problem != null && Profiles.current.value == null) show(problem)
        }
    }

    /** Opens the sign-in page when the session has ended. */
    fun checkSession(): Boolean {
        if (!Session.isSignedIn && !isFinishing) leaveFor(AccountActivity::class.java)
        return Session.isSignedIn
    }

    fun open(page: Fragment) = supportFragmentManager.commit {
        replace(R.id.page, page)
        addToBackStack(null)
    }

    fun goBack() {
        when {
            supportFragmentManager.backStackEntryCount > 0 -> supportFragmentManager.popBackStack()
            binding.tabs.selectedItemId != R.id.tab_home -> binding.tabs.selectedItemId = R.id.tab_home
            else -> finish()
        }
    }

    private fun pageFor(tab: Int): Fragment = when (tab) {
        R.id.tab_vehicles -> VehiclesFragment()
        R.id.tab_map -> MapFragment()
        R.id.tab_settings -> SettingsFragment()
        else -> DashboardFragment()
    }

    private fun leaveFor(screen: Class<*>) {
        startActivity(Intent(this, screen))
        finish()
    }
}

val Fragment.home get() = requireActivity() as HomeActivity
