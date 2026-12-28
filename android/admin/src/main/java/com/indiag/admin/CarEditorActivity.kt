package com.indiag.admin

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.indiag.admin.core.Car

/** Edit one car of an account. Every field is optional; the analysis uses what is filled in. */
class CarEditorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val registry = Settings(this).registry
        val account = intent.getStringExtra("account") ?: return finish()
        val existing = intent.getStringExtra("car")?.let { registry.car(account, it) }
        val id = existing?.id ?: registry.newCarId(account)

        fun field(hint: String, value: String, number: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(value)
            if (number) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        fun num(v: Double?) = v?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() } ?: ""
        val name = field("Name, e.g. the make and model", existing?.name.orEmpty())
        val cylinders = field("Cylinders", existing?.cylinders?.toString().orEmpty(), true)
        val displacement = field("Displacement, litres", num(existing?.displacementL), true)
        val fuel = field("Fuel: petrol, diesel, cng or hybrid", existing?.fuel.orEmpty())
        val turbo = CheckBox(this).apply { text = "Turbocharged"; isChecked = existing?.turbo == true }
        val idle = field("Idle speed, A/C off, rpm (from the tachometer)", num(existing?.idleRpm), true)
        val idleAc = field("Idle speed, A/C on, rpm", num(existing?.idleRpmAcOn), true)
        val drive = field("Drive: FWD, RWD or AWD", existing?.drive.orEmpty())
        val gears = field("Overall gear ratios, first gear first, separated by commas", existing?.gearRatios?.joinToString(", ") { num(it) }.orEmpty())
        val final = field("Final drive ratio", num(existing?.finalDrive), true)
        val tyre = field("Tyre size, e.g. 195/55R16", existing?.tyre.orEmpty())

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(this@CarEditorActivity, 16); setPadding(pad, pad, pad, pad)
            addView(Ui.text(this@CarEditorActivity, "Car in account $account", 20f, bold = true))
            addView(Ui.text(this@CarEditorActivity, "Gear ratios, final drive and tyre size let the analysis find the engine speed while driving and name wheel and driveline frequencies."))
            listOf(name, cylinders, displacement, fuel, turbo, idle, idleAc, drive, gears, final, tyre).forEach { addView(it) }
            addView(Ui.button(this@CarEditorActivity, "Save") {
                val ratios = gears.text.toString().split(",").mapNotNull { it.trim().toDoubleOrNull() }
                registry.putCar(account, Car(id, name.text.toString().trim().ifEmpty { id },
                    cylinders.text.toString().toIntOrNull(), displacement.text.toString().toDoubleOrNull(),
                    fuel.text.toString().trim(), turbo.isChecked,
                    idle.text.toString().toDoubleOrNull(), idleAc.text.toString().toDoubleOrNull(),
                    drive.text.toString().trim().uppercase(), ratios, final.text.toString().toDoubleOrNull(), tyre.text.toString().trim()))
                finish()
            })
            if (existing != null) addView(Ui.button(this@CarEditorActivity, "Delete this car") {
                AlertDialog.Builder(this@CarEditorActivity).setMessage("Delete ${existing.name}? Sessions that used it will use the account's other car, if it has just one.")
                    .setPositiveButton("Delete") { _, _ -> registry.removeCar(account, id); finish() }
                    .setNegativeButton("Keep", null).show()
            })
        }
        setContentView(ScrollView(this).apply { addView(column); Ui.fitSystemBars(this) })
    }
}
