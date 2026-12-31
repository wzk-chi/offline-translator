package dev.davidv.translator.ui.screens

import android.app.DatePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import dev.davidv.translator.R
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

internal const val HISTORY_TODAY = 0
internal const val HISTORY_ALL = -1

// A calendar date survives timezone changes. Zero follows the device's current day.
internal fun historyDate(year: Int, month: Int, day: Int): Int = year * 10000 + (month + 1) * 100 + day

internal fun historyDateAt(time: Long, zone: TimeZone): Int =
  GregorianCalendar(zone).run {
    timeInMillis = time
    historyDate(get(Calendar.YEAR), get(Calendar.MONTH), get(Calendar.DAY_OF_MONTH))
  }

internal fun historyDayRange(date: Int, zone: TimeZone): LongRange {
  val calendar = GregorianCalendar(zone)
  calendar.clear()
  calendar.set(date / 10000, date / 100 % 100 - 1, date % 100)
  val start = calendar.timeInMillis
  // The next local midnight may be 23 or 25 hours away.
  calendar.set(Calendar.DAY_OF_MONTH, calendar.get(Calendar.DAY_OF_MONTH) + 1)
  calendar.set(Calendar.HOUR_OF_DAY, 0)
  return start until calendar.timeInMillis
}

internal data class HistoryClock(val today: Int, val zone: TimeZone)

@Composable
internal fun rememberHistoryClock(): HistoryClock {
  val context = LocalContext.current
  fun now() = TimeZone.getDefault().let { HistoryClock(historyDateAt(System.currentTimeMillis(), it), it) }
  var clock by remember { mutableStateOf(now()) }
  DisposableEffect(context) {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) { clock = now() }
    }
    val filter = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
      addAction(Intent.ACTION_TIME_CHANGED)
      addAction(Intent.ACTION_TIMEZONE_CHANGED)
    }
    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    onDispose { context.unregisterReceiver(receiver) }
  }
  return clock
}

@Composable
internal fun HistoryDateMenu(selected: Int, today: Int, onSelect: (Int) -> Unit) {
  var expanded by remember { mutableStateOf(false) }
  var picking by rememberSaveable { mutableStateOf(false) }
  val context = LocalContext.current
  val todayLabel = stringResource(R.string.home_history_today)
  val allLabel = stringResource(R.string.home_history_all_dates)
  val label = when (selected) {
    HISTORY_TODAY -> todayLabel
    HISTORY_ALL -> allLabel
    else -> "%04d-%02d-%02d".format(selected / 10000, selected / 100 % 100, selected % 100)
  }
  Box {
    FilterChip(
      selected = selected != HISTORY_ALL,
      onClick = { expanded = true },
      label = { Text(label) },
      trailingIcon = { Icon(painterResource(R.drawable.expandmore), contentDescription = null) },
    )
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      DropdownMenuItem(text = { Text(todayLabel) }, onClick = {
        expanded = false
        onSelect(HISTORY_TODAY)
      })
      DropdownMenuItem(text = { Text(stringResource(R.string.home_history_pick_date)) }, onClick = {
        expanded = false
        picking = true
      })
      DropdownMenuItem(text = { Text(allLabel) }, onClick = {
        expanded = false
        onSelect(HISTORY_ALL)
      })
    }
  }
  if (picking) {
    DisposableEffect(context, selected, today) {
      val initial = if (selected > 0) selected else today
      val dialog = DatePickerDialog(context, { _, year, month, day ->
        picking = false
        val date = historyDate(year, month, day)
        onSelect(if (date == today) HISTORY_TODAY else date)
      }, initial / 10000, initial / 100 % 100 - 1, initial % 100)
      dialog.datePicker.maxDate = System.currentTimeMillis()
      dialog.setOnDismissListener { picking = false }
      dialog.show()
      onDispose {
        dialog.setOnDismissListener(null)
        dialog.dismiss()
      }
    }
  }
}
