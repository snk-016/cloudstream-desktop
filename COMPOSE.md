# Compose Desktop structure

Keep reusable Compose resources, UI state and view models in `:shared`. Window layouts and navigation entry points live in `:desktopApp`. Platform integrations use JVM source sets and are shared by the Windows and Linux builds.
