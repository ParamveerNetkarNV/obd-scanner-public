package com.example.obdalerts

import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Template
import androidx.car.app.model.Row as CarRow
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/** Android Auto entry point. Shows the same live sensors on the car screen. */
class AutoService : CarAppService() {
    // Accepts any host so the app works when installed outside the Play Store.
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen {
            if (Prefs.auto(carContext) && Prefs.adapter(carContext) != null) {
                ObdService.start(carContext)
            }
            return ObdScreen(carContext)
        }
    }
}

class ObdScreen(ctx: CarContext) : Screen(ctx) {
    private var mode = Monitor.Mode.ALL
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            handler.postDelayed(this, 3000)
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { handler.post(tick) }
            override fun onStop(owner: LifecycleOwner) { handler.removeCallbacks(tick) }
        })
    }

    override fun onGetTemplate(): Template {
        val rows = Monitor.filter(ObdState.rows, mode).take(MAX_ROWS)
        val list = ItemList.Builder()
        if (rows.isEmpty()) {
            list.setNoItemsMessage(
                if (mode == Monitor.Mode.WARNINGS) "No warnings" else "Nothing to show"
            )
        }
        rows.forEach {
            list.addItem(
                CarRow.Builder()
                    .setTitle((if (it.warning) "⚠ " else "") + it.name)
                    .addText(it.value)
                    .build()
            )
        }
        val label = when (mode) {
            Monitor.Mode.ALL -> "All"
            Monitor.Mode.WARNINGS -> "Warnings"
            Monitor.Mode.OTHERS -> "Others"
        }
        val filter = Action.Builder()
            .setTitle(label)
            .setOnClickListener {
                mode = when (mode) {
                    Monitor.Mode.WARNINGS -> Monitor.Mode.ALL
                    Monitor.Mode.ALL -> Monitor.Mode.OTHERS
                    Monitor.Mode.OTHERS -> Monitor.Mode.WARNINGS
                }
                invalidate()
            }
            .build()
        val rpm = ObdState.rows.firstOrNull { it.name == "Engine RPM" }
            ?.value?.substringBefore(' ')?.toFloatOrNull()
        val title = when {
            rpm != null && rpm > 0f -> "Engine running"
            rpm != null -> "Engine off"
            else -> ObdState.status
        }
        return ListTemplate.Builder()
            .setSingleList(list.build())
            .setTitle(title)
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(ActionStrip.Builder().addAction(filter).build())
            .build()
    }

    companion object {
        private const val MAX_ROWS = 30
    }
}
