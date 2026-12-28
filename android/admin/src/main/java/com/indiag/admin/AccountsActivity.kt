package com.indiag.admin

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import com.indiag.admin.core.Registry

/**
 * Accounts, the sensor phones in each, and each account's cars. Vehicle details are kept only on
 * this phone. An account may hold any number of sensor phones and cars; a session is processed
 * with the car chosen for it, else its sensor phone's usual car, else the account's only car.
 */
class AccountsActivity : Activity() {
    private lateinit var column: LinearLayout
    private lateinit var registry: Registry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@AccountsActivity, 16), Ui.dp(this@AccountsActivity, 16), Ui.dp(this@AccountsActivity, 16), Ui.dp(this@AccountsActivity, 16))
        }
        setContentView(ScrollView(this).apply { addView(column); Ui.fitSystemBars(this) })
    }

    override fun onResume() {
        super.onResume()
        registry = Settings(this).registry
        draw()
    }

    private fun draw() {
        column.removeAllViews()
        column.addView(Ui.text(this, "Accounts and cars", 22f, bold = true))
        column.addView(Ui.text(this, "Name the account each sensor phone belongs to, and the cars of that account. " +
            "Use the same names as when pairing (tools/pair.py --account)."))

        val seen = Settings(this).store.sessions().map { it.device }.distinct()
        val unassigned = (seen + registry.knownDevices().map { it.id }).distinct().filter { registry.accountOf(it) == null }
        if (unassigned.isNotEmpty()) {
            column.addView(Ui.text(this, "Sensor phones not in an account", 18f, bold = true))
            for (id in unassigned) column.addView(Ui.button(this, "Assign ${registry.device(id).label.ifEmpty { id.take(8) }} ($id)") { assignDevice(id) })
        }

        for (account in registry.accountNames()) {
            column.addView(Ui.text(this, account, 20f, bold = true))
            column.addView(Ui.text(this, "Sensor phones", 15f, bold = true))
            val phones = registry.devicesOf(account)
            if (phones.isEmpty()) column.addView(Ui.text(this, "None yet."))
            for (d in phones) {
                val usual = d.car?.let { registry.car(account, it)?.name }
                column.addView(Ui.button(this, "${d.label.ifEmpty { d.id.take(8) }}  (${d.id.take(8)})  usual car: ${usual ?: "—"}") { editDevice(account, d.id) })
            }
            column.addView(Ui.text(this, "Cars", 15f, bold = true))
            val cars = registry.cars(account)
            if (cars.isEmpty()) column.addView(Ui.text(this, "None yet."))
            for (car in cars) {
                column.addView(Ui.button(this, "${car.name}${car.cylinders?.let { "  ($it cyl)" } ?: ""}") {
                    startActivity(Intent(this, CarEditorActivity::class.java).putExtra("account", account).putExtra("car", car.id))
                })
            }
            column.addView(Ui.button(this, "Add a car to $account") {
                startActivity(Intent(this, CarEditorActivity::class.java).putExtra("account", account))
            })
        }
        column.addView(Ui.button(this, "Add an account") {
            Ui.ask(this, "Account name (letters, digits, - and _)") { name ->
                if (!registry.addAccount(name)) AlertDialog.Builder(this).setMessage("That name is not valid or already exists.").setPositiveButton("OK", null).show()
                draw()
            }
        })
    }

    private fun assignDevice(id: String) {
        val accounts = registry.accountNames()
        if (accounts.isEmpty()) {
            AlertDialog.Builder(this).setMessage("Add an account first.").setPositiveButton("OK", null).show()
            return
        }
        Ui.choose(this, "Account for ${id.take(8)}", accounts) { a ->
            Ui.ask(this, "Name for this sensor phone", registry.device(id).label) { label ->
                registry.assign(id, accounts[a], label, null)
                draw()
            }
        }
    }

    private fun editDevice(account: String, id: String) {
        val cars = registry.cars(account)
        val options = listOf("Rename") + (if (cars.isNotEmpty()) listOf("Set its usual car") else emptyList()) + listOf("Move to another account", "Remove from account")
        Ui.choose(this, registry.device(id).label.ifEmpty { id.take(8) }, options) { i ->
            when (options[i]) {
                "Rename" -> Ui.ask(this, "Name", registry.device(id).label) { registry.assign(id, account, it, registry.device(id).car); draw() }
                "Set its usual car" -> Ui.choose(this, "Usual car", cars.map { it.name } + "None") { c ->
                    registry.assign(id, account, registry.device(id).label, cars.getOrNull(c)?.id); draw()
                }
                "Move to another account" -> assignDevice(id)
                else -> { registry.assign(id, null, registry.device(id).label, null); draw() }
            }
        }
    }
}
