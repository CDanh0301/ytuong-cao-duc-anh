package com.example.test2.security

import android.content.Context
import com.google.firebase.appcheck.AppCheckProviderFactory
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

internal object AppCheckFactoryProvider {
    fun createFactory(context: Context): AppCheckProviderFactory {
        return DebugAppCheckProviderFactory.getInstance()
    }
}
