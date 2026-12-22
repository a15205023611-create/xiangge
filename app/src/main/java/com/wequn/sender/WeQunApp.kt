package com.wequn.sender

import android.app.Application
import com.wequn.sender.data.repository.AppDataRepository

class WeQunApp : Application() {

    lateinit var repository: AppDataRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        repository = AppDataRepository(this)
    }

    companion object {
        @Volatile
        lateinit var instance: WeQunApp
            private set
    }
}
