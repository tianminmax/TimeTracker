package net.activitywatch.android.timetracker

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.timetracker.core.SyncedDevice
import app.timetracker.plugins.webdav.WebDavPlugin
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.activitywatch.android.MainActivity
import net.activitywatch.android.R
import net.activitywatch.android.databinding.FragmentDevicesBinding
import net.activitywatch.android.databinding.RowAppUsageBinding

class DevicesFragment : Fragment(R.layout.fragment_devices) {
    private var cacheRead: Job? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentDevicesBinding.bind(view)
        val host = requireActivity() as MainActivity
        val owner = viewLifecycleOwner
        binding.syncNow.setOnClickListener {
            binding.syncNow.isEnabled = false
            owner.lifecycleScope.launch {
                val local = if (hasUsageAccess(host)) {
                    host.refreshLocalUsage()?.join()
                    host.pluginContext()
                } else null
                try {
                    WebDavPlugin.synchronize(host.applicationContext, local)
                } finally {
                    binding.syncNow.isEnabled = !WebDavPlugin.syncStatus.value.running
                }
            }
        }
        binding.webdavSettings.setOnClickListener {
            WebDavPlugin.show(host, owner.lifecycleScope, host.pluginContext()) {
                if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) refreshCache(binding, host)
            }
        }
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                WebDavPlugin.syncStatus.collect { status ->
                    binding.syncNow.isEnabled = !status.running
                    binding.syncStatus.text = when {
                        status.running -> getString(R.string.devices_sync_running)
                        status.completed != null -> getString(
                            R.string.devices_sync_result, timestamp.format(status.completed), status.message.orEmpty()
                        )
                        else -> status.message ?: getString(R.string.devices_sync_initial)
                    }
                    if (!status.running) refreshCache(binding, host)
                }
            }
        }
    }

    private fun refreshCache(binding: FragmentDevicesBinding, host: MainActivity) {
        cacheRead?.cancel()
        cacheRead = viewLifecycleOwner.lifecycleScope.launch {
            val devices = try {
                host.pluginContext().syncedActivities?.devices().orEmpty()
                    .sortedWith(compareBy({ it.displayName }, { it.id }))
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                binding.deviceRows.removeAllViews()
                binding.devicesStatus.setText(R.string.devices_cache_error)
                return@launch
            }
            binding.devicesStatus.text = if (devices.isEmpty()) getString(R.string.devices_cache_empty)
                else resources.getQuantityString(R.plurals.devices_cache_count, devices.size, devices.size)
            binding.deviceRows.removeAllViews()
            devices.forEach { device ->
                val label = device.displayName.ifBlank { device.id }
                val row = RowAppUsageBinding.inflate(layoutInflater, binding.deviceRows, false)
                row.appLabel.text = label
                row.appDuration.setText(R.string.devices_cached_badge)
                row.root.isFocusable = true
                row.root.setOnClickListener { showDevice(label, device) }
                binding.deviceRows.addView(row.root)
            }
        }
    }

    private fun showDevice(label: String, device: SyncedDevice) {
        AlertDialog.Builder(requireContext())
            .setTitle(label)
            .setMessage(getString(
                R.string.devices_coverage, timestamp.format(device.coverage.start), timestamp.format(device.coverage.end)
            ))
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private val timestamp: DateTimeFormatter
        get() = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
}
