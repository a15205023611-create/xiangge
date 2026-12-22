package com.wequn.sender

import android.app.Application
import com.wequn.sender.data.repository.AppDataRepository
import com.wequn.sender.engine.TaskController

class WeQunApp : Application() {

    lateinit var repository: AppDataRepository
        private set

    lateinit var taskController: TaskController
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        repository = AppDataRepository(this)
        taskController = TaskController(this, repository)
    }

    companion object {
        @Volatile
        lateinit var instance: WeQunApp
            private set
    }
}
