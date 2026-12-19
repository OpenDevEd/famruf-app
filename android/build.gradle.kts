plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
}

// All build output goes to famruf-app/build/ (a local, gitignored symlink to
// this machine's build folder; see the repository README).
allprojects {
    layout.buildDirectory.set(rootDir.resolve("../build/android/${project.name}"))
}
