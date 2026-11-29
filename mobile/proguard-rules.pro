# The ActivityWatch native library encodes the class and method names in JNI symbols.
-keep class net.activitywatch.android.RustInterface {
    native <methods>;
}

# FragmentManager restores this fragment by class name.
-keep class net.activitywatch.android.timetracker.TodayUsageFragment {
    public <init>();
}
-keep class net.activitywatch.android.timetracker.DashboardFragment {
    public <init>();
}
-keep class net.activitywatch.android.timetracker.DevicesFragment {
    public <init>();
}

# ServiceLoader reads the service interface and provider names from META-INF/services.
-keepnames interface app.timetracker.core.TimeTrackerPlugin
-keep,allowoptimization class * implements app.timetracker.core.TimeTrackerPlugin {
    public <init>();
}
